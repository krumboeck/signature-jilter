package at.universalnet.signature;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.sendmail.jilter.JilterStatus;

/**
 * Protocol state of ONE milter message (one MilterHandler instance):
 * collected message headers, the From address, the sender domain and the
 * accumulated raw body bytes. Owns the domain gate decision.
 */
public class MilterSession {

	private static final Logger LOG = LoggerFactory.getLogger(MilterSession.class);

	private static final Set<String> HEADER_LIST = new HashSet<String>() {
		private static final long serialVersionUID = 1L;
		{
			add("Content-Type");
			add("Content-Transfer-Encoding");
			add("Content-Disposition");
		}
	};

	private static final Pattern FROM_PATTERN = Pattern.compile("<([^>]*)>");

	private final Set<String> domainList;
	private final Map<String, String> messageHeaders = new HashMap<>();
	private final ByteArrayOutputStream body = new ByteArrayOutputStream();

	private String fromAddress = null;
	private String senderDomain = null;

	public MilterSession(Set<String> configuredDomains) {
		this.domainList = configuredDomains;
	}

	/** Records the envelope From address; returns the jilter status. */
	public JilterStatus envfrom(String[] argv) {
		if (argv.length > 0) {
			fromAddress = argv[0];
			Matcher matcher = FROM_PATTERN.matcher(fromAddress);
			if (matcher.find()) {
				fromAddress = matcher.group(1);
			}
			senderDomain = fromAddress.replaceFirst("^.*@", "");
			LOG.debug("From: " + fromAddress + " (domain: " + senderDomain + ")");
		} else {
			LOG.warn("From address not found!");
		}
		return JilterStatus.SMFIS_CONTINUE;
	}

	/** Records a message header if it is relevant for body parsing. */
	public void header(String headerf, String headerv) {
		if (HEADER_LIST.contains(headerf)) {
			messageHeaders.put(headerf, headerv);
			LOG.debug("Header " + headerf + ": " + headerv);
		}
	}

	/** Appends a body chunk; returns TEMPFAIL on stream errors. */
	public JilterStatus body(ByteBuffer bodyp) {
		try {
			body.write(bodyp.array());
			body.flush();
		} catch (IOException e) {
			LOG.error("Error writing body to byte stream", e);
			return JilterStatus.SMFIS_TEMPFAIL;
		}
		return JilterStatus.SMFIS_CONTINUE;
	}

	/** True if the sender domain is configured for signature processing. */
	public boolean isDomainProcessed() {
		if (fromAddress == null) {
			return false;
		}
		String domain = fromAddress.replaceFirst("^.*@", "");
		return domainList.contains(domain);
	}

	public String getFromAddress() {
		return fromAddress;
	}

	public String getSenderDomain() {
		return senderDomain;
	}

	public Map<String, String> getMessageHeaders() {
		return messageHeaders;
	}

	public byte[] getBodyBytes() {
		return body.toByteArray();
	}
}
