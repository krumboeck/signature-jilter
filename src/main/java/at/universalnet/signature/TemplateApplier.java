package at.universalnet.signature;

import java.io.IOException;
import java.io.StringWriter;
import java.io.Writer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jakarta.mail.BodyPart;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import at.universalnet.ldap.service.PersonAttributeResolverService;
import at.universalnet.signature.config.MilterHandlerProperties;
import at.universalnet.signature.config.TemplatePathResolver;
import at.universalnet.signature.service.SignaturePhotoService;
import at.universalnet.signature.service.TemplateCidMethod;
import at.universalnet.signature.service.ToDataUrlMethod;
import at.universalnet.signature.util.LdapAttributeReader;
import freemarker.template.Configuration;
import freemarker.template.Template;

/**
 * Applies the template to a parsed message: finds the mark in every
 * inline text part (recursively through multipart structures), resolves
 * the LDAP attributes, renders the template and splices the output into
 * the part.
 *
 * Template name resolution order (first match wins):
 * <ol>
 * <li>signature parameter — the {@code template} group of the mark in the
 * mail body,</li>
 * <li>LDAP attribute — {@code template.ldap.template.attribute} overrides
 * the mark's name when the attribute has a value on the person entry,</li>
 * <li>domain name — multidomain path resolution (domain directory first,
 * flat root as fallback) applies to whichever name won,</li>
 * <li>default — {@code template.default.name} is tried when the resolved
 * name cannot be loaded (TemplateException as before when unset).</li>
 * </ol>
 *
 * Photo embedding (template.photo-mode, Issue #5): the effective mode for
 * a mark is {@code template.photo-mode.<name>} (per-template override)
 * or the global {@code template.photo-mode}. In {@code cid} mode the
 * data model additionally provides the {@code photoCid} placeholder and
 * the photo part itself is attached to the message multipart after
 * template application (see {@link #attachPendingInlineParts()}).
 *
 * Short mark (Issue #9): {@code template.mark.default-pattern} enables an
 * optional second, short mark (e.g. {@code #signature#}) whose template
 * is derived from the sender domain (resolution chain: the pattern's
 * {@code template} group >
 * {@code template.mark.default-template-overrides.<domain>} >
 * {@code template.mark.default-template}; nothing configured leaves the
 * raw mark and the mail is delivered unchanged). The classic mark pass
 * runs first and the short mark pass over its result — a body carrying
 * both marks gets both replaced.
 *
 * <p>The LDAP template attribute override
 * ({@code template.ldap.template.attribute}) applies to the short mark as
 * well — AFTER the pattern/domain/global chain, on the person of the
 * From address (the short mark has no alias segment), with the same
 * level-2 semantics as the classic mark.
 */
public class TemplateApplier {

	private static final Logger LOG = LoggerFactory.getLogger(TemplateApplier.class);

	private static final String MIMETYPE_TEXT_PLAIN = "text/plain";
	private static final String MIMETYPE_TEXT_HTML = "text/html";

	private static final String PHOTO_MODE_CID = "cid";

	private static final String PHOTO_MODE_NONE = "none";

	private static final String MODEL_KEY_PHOTO_CID = "photoCid";

	private static final String TRACE_ALL = "all";

	private final MilterHandlerProperties properties;
	private final String traceBody;
	private final PersonAttributeResolverService personAttributeResolverService;
	private final Configuration templateConfig;
	private final ToDataUrlMethod toDataUrlMethod;
	private final TemplatePathResolver templatePathResolver;
	private final SignaturePhotoService signaturePhotoService;

	private final Pattern markPattern;

	/** Short mark pattern (Issue #9) — null when the feature is OFF. */
	private final Pattern shortMarkPattern;

	private final Pattern bodyStartPattern;
	private final Pattern bodyEndPattern;

	/** Set per message before processing (sender context of the mark). */
	private String fromAddress;
	private String senderDomain;

	/**
	 * Inline parts created while the marks of this message were rendered
	 * (cid photo mode with photo, and template directory files via the
	 * {@code cid()} method, Issue #6) — appended to the message multipart
	 * by {@link #attachPendingInlineParts()} after applyTemplate.
	 */
	private final List<BodyPart> pendingInlineParts = new ArrayList<>();

	private final TemplateCidMethod templateCidMethod;

	public TemplateApplier(MilterHandlerProperties properties,
			String traceBody,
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
		this.markPattern = Pattern.compile(properties.getMarkPattern());
		// Short mark (Issue #9): compiled only when configured — empty/unset
		// leaves it null and the pass is skipped entirely, so the classic
		// mark search alone decides (byte-identical for existing
		// deployments).
		String shortMarkConfiguration = properties.getMarkDefaultPattern();
		if (shortMarkConfiguration != null && !shortMarkConfiguration.isBlank()) {
			this.shortMarkPattern = Pattern.compile(shortMarkConfiguration);
		} else {
			this.shortMarkPattern = null;
		}
		this.bodyStartPattern = Pattern.compile(properties.getHtmlBodyStartPattern());
		this.bodyEndPattern = Pattern.compile(properties.getHtmlBodyEndPattern());
		// Template CID method (Issue #6): one instance per mail keeps the
		// CID cache and deduplicates file parts across all marks/parts of
		// this message; its created parts land in the pending list above.
		// The sender domain is read lazily at render time (bindMessage ran
		// by then), so multidomain candidate order matches the template.
		this.templateCidMethod = new TemplateCidMethod(signaturePhotoService, properties.getDir(),
				templatePathResolver, () -> senderDomain, pendingInlineParts);
	}

	/** Binds the sender context of the current message. */
	public void bindMessage(String fromAddress, String senderDomain) {
		this.fromAddress = fromAddress;
		this.senderDomain = senderDomain;
	}

	public void applyTemplate(MimeMessage message)
			throws IOException, MessagingException, TemplateException, MarkNotFoundException {
		Object content = message.getContent();

		if (content instanceof String) {
			LOG.debug("Multipart: no");
			String contentType = message.getContentType();
			LOG.debug("Content type: " + contentType);
			if (contentType.startsWith(MIMETYPE_TEXT_PLAIN) || contentType.startsWith(MIMETYPE_TEXT_HTML)) {
				List<Locale> locales = getLocales(message);
				String newContent = applyTemplateToText((String) content, contentType, locales);
				message.setContent(newContent, contentType);
				message.saveChanges();
			} else {
				throw new TemplateException("Unknown content type: " + contentType);
			}
		} else if (content instanceof Multipart) {
			LOG.debug("Multipart: yes");
			Multipart multipart = (Multipart) content;
			applyTemplate(multipart);
			message.saveChanges();
		} else {
			throw new TemplateException("Unknown content object: " + content.getClass().getName());
		}
		attachPendingInlineParts(message);
	}

	/**
	 * Appends the inline parts created during template application (cid
	 * photo mode with photo, template directory files via {@code cid()})
	 * to the message: a multipart/related structure is created or reused so
	 * the inline images sit next to the text they belong to, as every
	 * mainstream mail client expects for Content-ID references. String
	 * content messages become multipart/related with the rendered text
	 * (represented as a message part) plus the inline parts. Without
	 * pending inline parts the message structure is left completely
	 * unchanged (dataurl/none mode, no photo in LDAP, no cid() calls or
	 * only missing files).
	 */
	private void attachPendingInlineParts(MimeMessage message)
			throws MessagingException, IOException {
		if (pendingInlineParts.isEmpty()) {
			return;
		}
		LOG.debug("Attaching " + pendingInlineParts.size() + " inline part(s)");

		Object content = message.getContent();
		if (content instanceof Multipart) {
			Multipart multipart = (Multipart) content;
			for (BodyPart inlinePart : pendingInlineParts) {
				multipart.addBodyPart(inlinePart);
			}
			message.setContent(multipart, multipart.getContentType());
			message.saveChanges();
			return;
		}

		// String content: wrap the rendered body together with the inline
		// part(s) into a new multipart/related.
		String body = content instanceof String stringContent ? stringContent : "";
		String contentType = message.getContentType();
		LOG.warn("String body with CID inline part is not a common shape — wrapping into multipart/related");

		MimeBodyPart bodyPart = new MimeBodyPart();
		bodyPart.setContent(body, MIMETYPE_TEXT_PLAIN + "; charset=UTF-8");
		MimeMultipart related = new MimeMultipart("related");
		related.addBodyPart(bodyPart);
		for (BodyPart inlinePart : pendingInlineParts) {
			related.addBodyPart(inlinePart);
		}
		message.removeHeader("Content-Type");
		message.setContent(related, related.getContentType());
		message.saveChanges();
		if (contentType != null && contentType.startsWith(MIMETYPE_TEXT_HTML)) {
			LOG.debug("Original html content type replaced by multipart/related: {}", contentType);
		}
	}

	private void applyTemplate(Multipart multipart)
			throws MessagingException, IOException, TemplateException, MarkNotFoundException {
		LOG.debug("Process multipart");
		if (multipart instanceof MimeMultipart) {
			MimeMultipart mimeMultipart = (MimeMultipart) multipart;
			if (mimeMultipart.getPreamble() != null) {
				LOG.debug("Multipart preamble: " + mimeMultipart.getPreamble());
			}
		}
		boolean changes = false;
		for (int i = 0; i < multipart.getCount(); i++) {
			LOG.debug("Process part with index " + i);
			BodyPart part = multipart.getBodyPart(i);
			Object partContent = part.getContent();
			if (partContent instanceof Multipart) {
				try {
					applyTemplate((Multipart) partContent);
					changes = true;
				} catch (MarkNotFoundException e) {
					// Do nothing.
				}
			}
			if (!(partContent instanceof String)) {
				continue;
			}

			String contentType = part.getContentType();
			String disp = part.getDisposition();
			if (disp == null || disp.equalsIgnoreCase(Part.INLINE)) {
				if (contentType.startsWith(MIMETYPE_TEXT_PLAIN) || contentType.startsWith(MIMETYPE_TEXT_HTML)) {
					List<Locale> locales = null;
					if (part instanceof MimeBodyPart) {
						locales = getLocales((MimeBodyPart) part);
					}
					try {
						String newContent = applyTemplateToText((String) partContent, contentType, locales);
						part.setContent(newContent, contentType);
						changes = true;
					} catch (MarkNotFoundException e) {
						// Do nothing.
					}
				} else {
					throw new TemplateException("Unknown content type: " + contentType);
				}
			}
		}
		if (!changes) {
			throw new MarkNotFoundException("No part has any mark");
		}
	}

	private String applyTemplateToText(String content, String contentType, List<Locale> locales)
			throws MarkNotFoundException, TemplateException {
		String temp = content;
		boolean replaced = false;
		try {
			// Deterministic order (Issue #9): pass 1 — the classic mark.
			temp = applyClassicMark(temp, contentType, locales);
			replaced = true;
		} catch (MarkNotFoundException e) {
			// no classic mark in this part — do nothing; the short mark
			// pass runs over the unchanged text
		}
		String shortMarkResult = applyShortMark(temp, contentType, locales);
		if (shortMarkResult != null) {
			// pass 2 — the short mark, over the classic result
			temp = shortMarkResult;
			replaced = true;
		}
		if (!replaced) {
			throw new MarkNotFoundException();
		}
		return temp;
	}

	/**
	 * Classic mark pass (Issue #9: the former applyTemplate(String,...),
	 * only renamed — behaviour unchanged): finds the FIRST mark of
	 * template.mark.pattern in the text part, resolves the person data for
	 * the mark's (alias) address, renders the template and splices the
	 * output in place of the mark.
	 */
	private String applyClassicMark(String content, String contentType, List<Locale> locales)
			throws MarkNotFoundException, TemplateException {
		String temp = content;

		if (traceBody.equalsIgnoreCase(TRACE_ALL)) {
			LOG.debug("Body (before):\n" + content);
		}
		LOG.debug("Try to find mark");
		Matcher matcher = markPattern.matcher(temp);
		if (matcher.find()) {
			LOG.debug("Mark found");
			String templateName = matcher.group("template");
			String mailAddress = matcher.group("mailAddress");

			String alternateAtCharacter = properties.getMarkAlternateAtChar();
			if (mailAddress != null && !mailAddress.contains("@") && alternateAtCharacter != null) {
				LOG.debug("Replace alternate at-sign in mail address: " + mailAddress + " (" + alternateAtCharacter + ")");
				mailAddress = mailAddress.replace(alternateAtCharacter, "@");
			}

			LOG.debug("Template: " + templateName);
			LOG.debug("Mail address: " + mailAddress);
			LOG.debug("Mark starts: " + matcher.start());
			LOG.debug("Mark stops: " + matcher.end());

			if (mailAddress == null) {
				mailAddress = fromAddress;
				LOG.debug("Use \"From\" address because \"Mail address\" value not found: " + mailAddress);
			}

			Locale locale = null;
			if (locales != null && !locales.isEmpty()) {
				locale = locales.get(0);
				LOG.debug("Locale: " + locale);
			}
			Object personAttributes = getPersonAttributesByMail(mailAddress);
			templateName = applyLdapTemplateOverride(templateName, personAttributes);
			String photoMode = properties.effectivePhotoMode(templateName);
			Template template = getTemplate(templateName, contentType, locale);
			Map<String, Object> root = new HashMap<>();
			root.put("ldap", personAttributes);
			root.put("templateName", templateName);
			root.put("mailAddress", mailAddress);
			root.put("toDataUrl", toDataUrlMethod);
			// Template CID method (Issue #6): cid('logo.png') embeds files
			// from the template directory as MIME part and returns the CID.
			root.put("cid", templateCidMethod);
			String photoCid = providePhotoCid(photoMode, personAttributes);
			if (photoCid != null) {
				root.put(MODEL_KEY_PHOTO_CID, photoCid);
			} else if (PHOTO_MODE_CID.equals(photoMode)) {
				// cid mode without photo: the placeholder stays empty so
				// templates with <img src="cid:${photoCid}"> render a dead
				// reference at worst — documented fallback behaviour.
				root.put(MODEL_KEY_PHOTO_CID, "");
			}
			String templateOutput = processTemplate(template, root);
			templateOutput = getBody(templateOutput);

			temp = temp.substring(0, matcher.start()) + templateOutput + temp.substring(matcher.end());
		} else {
			throw new MarkNotFoundException();
		}

		return temp;
	}

	/**
	 * Short mark pass (Issue #9): when {@code template.mark.default-pattern}
	 * is configured, the FIRST short mark (e.g. {@code #signature#}) in
	 * the text part is replaced by the template resolved for the sender
	 * domain — same render pipeline as the classic mark (LDAP attributes,
	 * toDataUrl, cid(), photoCid all work alike). Runs AFTER the classic
	 * mark pass, over its result — a body carrying both marks gets both
	 * replaced (classic first, then short).
	 *
	 * <p>The pass NEVER fails the mail: with the pattern unset it returns
	 * null (feature off, the literal text stays untouched — existing
	 * deployments behave byte-identically); an unresolved template chain
	 * logs a WARN and leaves the raw mark in place; person/template errors
	 * propagate exactly like the classic pass (mail delivered, raw mark
	 * visible).
	 *
	 * @return the text with the short mark replaced, or null when this pass
	 *         changed nothing (feature off, no mark found, or an
	 *         unresolved chain — warning logged)
	 */
	private String applyShortMark(String content, String contentType, List<Locale> locales)
			throws TemplateException {
		if (shortMarkPattern == null) {
			return null;
		}
		Matcher matcher = shortMarkPattern.matcher(content);
		if (!matcher.find()) {
			return null;
		}
		LOG.debug("Short mark found: " + matcher.group());

		String templateName = shortMarkTemplateName(matcher);
		if (templateName == null) {
			LOG.warn("Short mark \"" + matcher.group() + "\" found but no template configured (no usable template "
					+ "group in template.mark.default-pattern, no "
					+ "template.mark.default-template-overrides.<domain> for the sender domain, no global "
					+ "template.mark.default-template) — leaving the raw mark, the mail is delivered unchanged");
			return null;
		}
		LOG.debug("Short mark template: " + templateName);

		Locale locale = null;
		if (locales != null && !locales.isEmpty()) {
			locale = locales.get(0);
			LOG.debug("Locale: " + locale);
		}
		// The short mark has no alias segment: the person data comes from
		// the From address bound for this message.
		Object personAttributes = getPersonAttributesByMail(fromAddress);
		// Level 2 like the classic mark (Issue #9 consistency): a
		// configured template.ldap.template attribute on the person of the
		// From address overrides the chain result — same semantics as in
		// applyClassicMark (unconfigured/blank/missing keeps the name).
		templateName = applyLdapTemplateOverride(templateName, personAttributes);
		String photoMode = properties.effectivePhotoMode(templateName);
		Template template = getTemplate(templateName, contentType, locale);
		Map<String, Object> root = new HashMap<>();
		root.put("ldap", personAttributes);
		root.put("templateName", templateName);
		root.put("mailAddress", fromAddress);
		root.put("toDataUrl", toDataUrlMethod);
		root.put("cid", templateCidMethod);
		String photoCid = providePhotoCid(photoMode, personAttributes);
		if (photoCid != null) {
			root.put(MODEL_KEY_PHOTO_CID, photoCid);
		} else if (PHOTO_MODE_CID.equals(photoMode)) {
			root.put(MODEL_KEY_PHOTO_CID, "");
		}
		String templateOutput = processTemplate(template, root);
		templateOutput = getBody(templateOutput);

		return content.substring(0, matcher.start()) + templateOutput + content.substring(matcher.end());
	}

	/**
	 * Short mark template name resolution chain (Issue #9), first hit
	 * wins:
	 * <ol>
	 * <li>the {@code template} named group of the configured pattern, when
	 * the pattern has one and the matched value is non-blank,</li>
	 * <li>the per-domain override for the EFFECTIVE sender domain
	 * ({@code template.mark.default-template-overrides.<domain>} — the
	 * domain after {@code template.domain.aliases} mapping, the same
	 * alias list the multidomain template directories use),</li>
	 * <li>the global {@code template.mark.default-template}.</li>
	 * </ol>
	 * Nothing configured at all returns null — the caller leaves the raw
	 * mark and the mail is delivered unchanged (WARN).
	 */
	private String shortMarkTemplateName(Matcher matcher) {
		String patternTemplateName = null;
		try {
			patternTemplateName = matcher.group("template");
		} catch (IllegalArgumentException e) {
			LOG.debug("Short mark pattern has no \"template\" group — resolving via domain/default: "
					+ properties.getMarkDefaultPattern());
		}
		if (patternTemplateName != null && !patternTemplateName.isBlank()) {
			LOG.debug("Short mark template from the pattern's template group: " + patternTemplateName);
			return patternTemplateName;
		}
		String effectiveDomain = templatePathResolver.effectiveSenderDomain(senderDomain);
		String domainOverride = effectiveDomain == null ? null
				: properties.getMarkDefaultTemplateOverrides().get(effectiveDomain);
		if (domainOverride != null && !domainOverride.isBlank()) {
			LOG.debug("Short mark template from domain override " + effectiveDomain + ": " + domainOverride);
			return domainOverride;
		}
		String globalDefault = properties.getMarkDefaultTemplate();
		if (globalDefault != null && !globalDefault.isBlank()) {
			LOG.debug("Short mark template from global default: " + globalDefault);
			return globalDefault;
		}
		return null;
	}

	/**
	 * Photo embedding for one mark (Issue #5, cid mode): when the effective
	 * photo mode is {@code cid} and the person has a photo, a random
	 * Content-ID core is generated, the corresponding MIME photo part is
	 * created and parked for {@link #attachPendingInlineParts(MimeMessage)},
	 * and the photoCid placeholder value is returned for the data model.
	 *
	 * @return the photoCid placeholder value, or null when this mark does
	 *         not get a CID photo (dataurl/none mode, cid mode without
	 *         photo)
	 */
	private String providePhotoCid(String photoMode, Object personAttributes) {
		if (!PHOTO_MODE_CID.equals(photoMode)) {
			return null;
		}
		byte[] photo = signaturePhotoService.extractPhoto(personAttributes);
		if (photo == null) {
			LOG.debug("Photo mode cid, but person has no photo — no photo part");
			return null;
		}
		String photoCid = signaturePhotoService.generatePhotoCid();
		try {
			pendingInlineParts.add(signaturePhotoService.buildPhotoPart(photo, photoCid));
		} catch (MessagingException e) {
			// Building the photo part must never fail the mail; the absent
			// placeholder renders the template without a working CID
			// reference (documented fallback).
			LOG.error("Could not build the photo MIME part for photoCid " + photoCid, e);
			return null;
		}
		LOG.debug("Photo CID placeholder for this mark: " + photoCid);
		return photoCid;
	}

	private String getExtension(String contentType) {
		if (contentType.startsWith(MIMETYPE_TEXT_PLAIN)) {
			return "txt";
		} else if (contentType.startsWith(MIMETYPE_TEXT_HTML)) {
			return "html";
		}
		LOG.warn("Content-type: " + contentType + " unknown. Fallback to text/plain.");
		return "txt";
	}

	private Object getPersonAttributesByMail(String mailAddress) throws TemplateException {
		Object personAttributes = personAttributeResolverService.getPersonAttributesByMail(mailAddress);
		if (personAttributes == null) {
			throw new TemplateException("Entry could not be found with mail address: " + mailAddress);
		}
		return personAttributes;
	}

	/**
	 * Template resolution level 2 (LDAP attribute override): when
	 * {@code template.ldap.template.attribute} is configured and the person
	 * entry carries a value in that attribute, the attribute value replaces
	 * the template name from the mark. Any other outcome (feature disabled,
	 * attribute not mapped, attribute empty) keeps the mark's template name —
	 * a missing attribute never fails the mail.
	 *
	 * The person entry is the one resolved for the mark's mail address (the
	 * mark alias address if present, the From address otherwise) — the same
	 * person whose attributes fill the template.
	 */
	private String applyLdapTemplateOverride(String templateName, Object personAttributes) {
		String attributeName = properties.getLdapTemplateAttribute();
		if (attributeName == null || attributeName.isBlank()) {
			LOG.debug("LDAP template attribute not configured, keeping template from mark: " + templateName);
			return templateName;
		}
		String attributeValue = LdapAttributeReader.getStringAttribute(personAttributes, attributeName);
		if (attributeValue == null) {
			LOG.debug("LDAP attribute \"" + attributeName + "\" has no usable value, keeping template from mark: "
					+ templateName);
			return templateName;
		}
		LOG.info("Template \"" + templateName + "\" from mark overridden by LDAP attribute \"" + attributeName
				+ "\" with value \"" + attributeValue + "\"");
		return attributeValue;
	}

	private Template getTemplate(String name, String contentType, Locale locale) throws TemplateException {
		try {
			return loadTemplate(name, contentType, locale);
		} catch (TemplateException e) {
			// Template resolution level 4 (default fallback): when the
			// resolved template name (mark or LDAP attribute) cannot be
			// loaded and template.default.name is configured, the default
			// template is tried through the normal path resolution (domain
			// directory first, flat root as fallback) before giving up.
			String defaultName = properties.getDefaultName();
			if (defaultName == null || defaultName.isBlank() || defaultName.equals(name)) {
				throw e;
			}
			LOG.warn("Template \"" + name + "\" not found, falling back to default template \"" + defaultName + "\"");
			return loadTemplate(defaultName, contentType, locale);
		}
	}

	private Template loadTemplate(String name, String contentType, Locale locale) throws TemplateException {
		String extension = getExtension(contentType);
		String fileName = name + "." + extension;
		// Multidomain lookup with fallback: domain directory first, flat
		// template.dir root second (TemplatePathResolver keeps the flat
		// legacy behaviour when no domain subdirectories exist).
		IOException lastError = null;
		for (String path : templatePathResolver.resolveTemplatePaths(senderDomain, fileName)) {
			try {
				return templateConfig.getTemplate(path, locale);
			} catch (IOException e) {
				lastError = e;
				LOG.debug("Template not found at " + path + ", trying fallback");
			}
		}
		throw new TemplateException("Can't create template " + fileName, lastError);
	}

	private String processTemplate(Template template, Map<String, Object> root) {
		if (template == null) {
			return null;
		}
		Writer writer = new StringWriter();
		try {
			template.process(root, writer);
		} catch (Exception e) {
			LOG.error("Failed to process template " + template.getName(), e);
		}
		return writer.toString();
	}

	private List<Locale> getLocales(MimeMessage message) throws MessagingException {
		List<Locale> locales = null;
		if (message.getContentLanguage() != null && message.getContentLanguage().length > 0) {
			locales = new ArrayList<>();
			for (String languageTag : message.getContentLanguage()) {
				locales.add(Locale.forLanguageTag(languageTag));
			}
		}
		return locales;
	}

	private List<Locale> getLocales(MimeBodyPart part) throws MessagingException {
		List<Locale> locales = null;
		if (part.getContentLanguage() != null && part.getContentLanguage().length > 0) {
			locales = new ArrayList<>();
			for (String languageTag : part.getContentLanguage()) {
				locales.add(Locale.forLanguageTag(languageTag));
			}
		}
		return locales;
	}

	private String getBody(String content) {
		Matcher matcherStart = bodyStartPattern.matcher(content);
		Matcher matcherEnd = bodyEndPattern.matcher(content);
		if (matcherStart.find()) {
			if (matcherEnd.find()) {
				return content.substring(matcherStart.end(), matcherEnd.start());
			}
		}
		return content;
	}

}
