package at.universalnet.signature;

import java.io.UnsupportedEncodingException;
import java.nio.ByteBuffer;
import java.util.HashSet;
import java.util.Properties;
import java.util.Set;

import jakarta.annotation.PostConstruct;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

import com.sendmail.jilter.JilterEOMActions;
import com.sendmail.jilter.JilterHandler;
import com.sendmail.jilter.JilterHandlerAdapter;
import com.sendmail.jilter.JilterStatus;

import at.universalnet.ldap.service.PersonAttributeResolverService;
import at.universalnet.signature.config.MilterHandlerProperties;
import at.universalnet.signature.config.TemplatePathResolver;
import at.universalnet.signature.service.SignaturePhotoService;
import at.universalnet.signature.service.ToDataUrlMethod;
import freemarker.template.Configuration;

/**
 * Thin orchestrator of the milter callbacks: collects the protocol state in
 * a MilterSession (headers, from, domain gate, body bytes), converts between
 * raw bytes and MIME (MimeRewriter) and delegates the signature application
 * to the TemplateApplier.
 */
@Component
@Scope("prototype")
public class MilterHandler extends JilterHandlerAdapter {

	private static final Logger LOG = LoggerFactory.getLogger(MilterHandler.class);

	private static final String TRACE_ALL = "all";
	private static final String TRACE_ON_ERROR = "onError";
	private static final String TRACE_TRUE = "true";

	private final MilterHandlerProperties properties;
	private final String traceBody;
	private final PersonAttributeResolverService personAttributeResolverService;
	private final Configuration templateConfig;
	private final ToDataUrlMethod toDataUrlMethod;
	private final TemplatePathResolver templatePathResolver;
	private final SignaturePhotoService signaturePhotoService;

	private MilterSession session;

	public MilterHandler(MilterHandlerProperties properties,
			@Value("${trace.message.body:none}") String traceBody,
			PersonAttributeResolverService personAttributeResolverService,
			Configuration templateConfig,
			ToDataUrlMethod toDataUrlMethod,
			TemplatePathResolver templatePathResolver,
			SignaturePhotoService signaturePhotoService) {
		this.properties = properties;
		this.traceBody = traceBody;
		this.personAttributeResolverService = personAttributeResolverService;
		this.templateConfig = templateConfig;
		this.toDataUrlMethod = toDataUrlMethod;
		this.templatePathResolver = templatePathResolver;
		this.signaturePhotoService = signaturePhotoService;
	}

	@PostConstruct
	private void afterPropertiesSet() {
		session = new MilterSession(parseDomains(properties.getDomains()));
	}

	private static Set<String> parseDomains(String templateDomains) {
		Set<String> domains = new HashSet<>();
		if (templateDomains != null) {
			for (String domain : templateDomains.split(",")) {
				domains.add(domain.replaceAll("\\s+", ""));
			}
		}
		return domains;
	}

	@Override
	public int getSupportedProcesses() {
		return JilterHandler.PROCESS_CONNECT | JilterHandler.PROCESS_HELO | JilterHandler.PROCESS_ENVFROM
				| JilterHandler.PROCESS_ENVRCPT | JilterHandler.PROCESS_HEADER | JilterHandler.PROCESS_BODY;
	}

	@Override
	public int getRequiredModifications() {
		return SMFIF_CHGBODY;
	}

	@Override
	public JilterStatus envfrom(String[] argv, Properties properties) {
		return session.envfrom(argv);
	}

	@Override
	public JilterStatus header(String headerf, String headerv) {
		session.header(headerf, headerv);
		return JilterStatus.SMFIS_CONTINUE;
	}

	@Override
	public JilterStatus body(ByteBuffer bodyp) {
		return session.body(bodyp);
	}

	/** Factory hook for the MIME converter — overridable in tests. */
	protected MimeRewriter createMimeRewriter() {
		return new MimeRewriter();
	}

	@Override
	public JilterStatus eom(JilterEOMActions eomActions, Properties properties) {
		if (session.getFromAddress() == null) {
			LOG.warn("Filter didn't receive From address! TEMPFAIL");
			return JilterStatus.SMFIS_TEMPFAIL;
		}

		if (!session.isDomainProcessed()) {
			LOG.debug("We don't process, because the domain is not in our list: " + session.getSenderDomain());
			return JilterStatus.SMFIS_CONTINUE;
		}

		MimeRewriter mimeRewriter = createMimeRewriter();
		jakarta.mail.internet.MimeMessage mimeMessage =
				mimeRewriter.readEmailBody(session.getMessageHeaders(), session.getBodyBytes());
		if (mimeMessage == null) {
			LOG.warn("Filter couldn't parse message body! Continue without processing!");
			return JilterStatus.SMFIS_CONTINUE;
		}

		TemplateApplier templateApplier = new TemplateApplier(this.properties, traceBody,
				personAttributeResolverService, templateConfig, toDataUrlMethod, templatePathResolver,
				signaturePhotoService);
		templateApplier.bindMessage(session.getFromAddress(), session.getSenderDomain());

		boolean applied = false;
		try {
			LOG.info("Apply template to message from " + session.getFromAddress());
			templateApplier.applyTemplate(mimeMessage);
			applied = true;
		} catch (MarkNotFoundException e) {
			LOG.info("Mail contained no mark to replace");
		} catch (java.io.IOException | jakarta.mail.MessagingException | TemplateException e) {
			LOG.error("Unable to apply template", e);
			if (traceBody.equalsIgnoreCase(TRACE_ON_ERROR) || traceBody.equalsIgnoreCase(TRACE_TRUE)) {
				try {
					LOG.error("Body:\n" + new String(session.getBodyBytes(), "UTF-8"));
				} catch (UnsupportedEncodingException e1) {
					LOG.error("UnsupportedEncodingException", e);
				}
			}
		} catch (Exception e) {
			LOG.error("Caught unexpected exception", e);
		}

		if (applied) {
			LOG.info("Write message back");
			byte[] rawBody = mimeRewriter.writeEmailBody(mimeMessage);
			if (rawBody == null) {
				// Defensive: previously a null body would have crashed the
				// replacebody call; the mail stays untouched instead.
				LOG.error("Could not serialize the processed message back to a body — leaving the mail untouched");
				return JilterStatus.SMFIS_CONTINUE;
			}
			try {
				eomActions.replacebody(ByteBuffer.wrap(rawBody));
			} catch (java.io.IOException e) {
				LOG.error("Failed to replace body", e);
			}

			try {
				String bodypString = new String(rawBody, "UTF-8");
				if (traceBody.equalsIgnoreCase(TRACE_ALL)) {
					LOG.debug("Body (after):\n" + bodypString);
				}
			} catch (UnsupportedEncodingException e) {
				LOG.error("UnsupportedEncodingException", e);
			}
		}
		return JilterStatus.SMFIS_CONTINUE;
	}

	@Override
	public JilterStatus data() {
		return JilterStatus.SMFIS_CONTINUE;
	}
}
