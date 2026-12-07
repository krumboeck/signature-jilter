package at.universalnet.signature;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import at.universalnet.ldap.api.main.entry.ActiveDirectoryUser;
import at.universalnet.ldap.service.PersonAttributeResolverService;
import at.universalnet.signature.config.MilterHandlerProperties;
import at.universalnet.signature.config.TemplatePathResolver;
import at.universalnet.signature.service.BLOBService;
import at.universalnet.signature.service.BLOBServiceImpl;
import at.universalnet.signature.service.SignaturePhotoService;
import at.universalnet.signature.service.ToDataUrlMethod;
import freemarker.template.Configuration;
import jakarta.mail.BodyPart;
import jakarta.mail.Multipart;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;

/**
 * Unit tests for the multipart/related structure of CID inline parts
 * (since 1.4.1): parts referenced by {@code cid:} must sit in a
 * multipart/related subtree together with the html part that references
 * them (RFC 2387), not as loose siblings at the alternative/mixed root —
 * root placement is what mail clients (Roundcube, Apple Mail) display as
 * an extra attachment block next to the inline image.
 *
 * Structure contracts (related wrap + photo dedupe):
 * <ul>
 * <li>alternative(plain, html) with marks in both parts and cid photo
 * mode: {@code alternative(plain, related(html, photo))} — the plain part
 * stays untouched, ONE photo part, both rendered cid references share the
 * same Content-ID (dedupe across marks),</li>
 * <li>without inline parts (dataurl/none mode, no photo) the structure
 * stays EXACTLY as it was,</li>
 * <li>the String-body path keeps its 1.4.0 related wrap,</li>
 * <li>per-template photo-mode overrides (dataurl) stay without parts and
 * without structural change.</li>
 * </ul>
 *
 * Like PhotoCidTest the cid equality is a DIRECT two-string comparison:
 * the value read from the rendered {@code cid:…} reference against the
 * part's Content-ID header after {@code <>}-trim (RFC 2392, direct
 * comparison) —
 * never reconstructed by appending a domain.
 */
class RelatedWrapTest {

	private static final String MARK = "sig#(?<template>[^#]*)(#(?<mailAddress>[^#]*))?#sig";

	/** Minimal JPEG: SOI + APP0/JFIF header + EOI — detected as image/jpeg. */
	private static final byte[] JPEG = { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10, 0x46,
		0x49, 0x46, 0x00, 0x01, 0x01, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00, (byte) 0xFF, (byte) 0xD9 };

	/** Content-ID domain of every generated CID (SignaturePhotoService.CID_DOMAIN). */
	private static final String CID_DOMAIN = "signature.jilter";

	private static final String MULTIPART_RELATED = "multipart/related";

	@TempDir
	Path templateDir;

	// --- helpers -------------------------------------------------------------

	private Configuration freemarkerConfig() throws IOException {
		Configuration cfg = new Configuration(Configuration.VERSION_2_3_34);
		cfg.setDirectoryForTemplateLoading(templateDir.toFile());
		cfg.setDefaultEncoding("UTF-8");
		return cfg;
	}

	private MilterHandlerProperties properties() {
		MilterHandlerProperties properties = new MilterHandlerProperties();
		properties.setMarkPattern(MARK);
		properties.setVarPattern("\\$\\{([^\\}]*)\\}");
		properties.setHtmlBodyStartPattern("<body[^>]*>\\s*");
		properties.setHtmlBodyEndPattern("\\s*</body>");
		properties.setDir(templateDir.toString());
		properties.setDomains("example.com");
		return properties;
	}

	private SignaturePhotoService photoService() {
		try {
			return new SignaturePhotoService(
					new BLOBServiceImpl(new org.apache.tika.config.TikaConfig().getDetector()));
		} catch (Exception e) {
			throw new IllegalStateException("Tika detector unavailable", e);
		}
	}

	private TemplateApplier applier(MilterHandlerProperties properties,
			PersonAttributeResolverService resolver) throws IOException {
		ToDataUrlMethod toDataUrlMethod = new ToDataUrlMethod();
		injectBlobService(toDataUrlMethod);
		TemplateApplier applier = new TemplateApplier(properties, "none", resolver,
				freemarkerConfig(), toDataUrlMethod,
				new TemplatePathResolver(templateDir.toString(), ""), photoService());
		applier.bindMessage("sender@example.com", "example.com");
		return applier;
	}

	private static void injectBlobService(ToDataUrlMethod target) {
		try {
			java.lang.reflect.Field field = ToDataUrlMethod.class.getDeclaredField("blobService");
			field.setAccessible(true);
			field.set(target, (BLOBService) tikaBlobService());
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException("Cannot inject blobService", e);
		}
	}

	private static BLOBService tikaBlobService() {
		try {
			return new BLOBServiceImpl(new org.apache.tika.config.TikaConfig().getDetector());
		} catch (Exception e) {
			throw new IllegalStateException("Tika detector unavailable", e);
		}
	}

	private ActiveDirectoryUser photoUser() {
		ActiveDirectoryUser user = new ActiveDirectoryUser();
		user.setDisplayName("Foto Fränzi");
		user.setThumbnailPhoto(JPEG);
		return user;
	}

	private MimeMessage plainHtmlMessage(String plain, String html) throws Exception {
		MimeMessage message = new MimeMessage(jakarta.mail.Session.getInstance(new Properties()));
		MimeMultipart alternative = new MimeMultipart("alternative");
		BodyPart plainPart = new MimeBodyPart();
		plainPart.setContent(plain, "text/plain; charset=UTF-8");
		BodyPart htmlPart = new MimeBodyPart();
		htmlPart.setContent(html, "text/html; charset=UTF-8");
		alternative.addBodyPart(plainPart);
		alternative.addBodyPart(htmlPart);
		message.setContent(alternative);
		message.saveChanges();
		return message;
	}

	private void writeTemplate(String name, String content) throws IOException {
		Files.writeString(templateDir.resolve(name), content, StandardCharsets.UTF_8);
	}

	/** Content-ID header value after {@code <>}-trim (RFC 2392, direct comparison). */
	private static String unbracketed(String contentIdHeader) {
		String value = contentIdHeader.trim();
		while (value.startsWith("<")) {
			value = value.substring(1);
		}
		while (value.endsWith(">")) {
			value = value.substring(0, value.length() - 1);
		}
		return value;
	}

	/** The full {@code cid:…} value read from rendered content (source: the rendered text, never reconstructed). */
	private static String cidValueOf(String content) {
		int start = content.indexOf("cid:signature-photo.");
		if (start < 0) {
			throw new AssertionError("no photo cid: reference rendered in: " + content);
		}
		int end = start + "cid:".length();
		while (end < content.length()
				&& (Character.isLetterOrDigit(content.charAt(end)) || content.charAt(end) == '-'
						|| content.charAt(end) == '_' || content.charAt(end) == '.' || content.charAt(end) == '@')) {
			end++;
		}
		return content.substring(start + "cid:".length(), end);
	}

	/** Counts image/* parts anywhere in the tree — the dedupe proof (one part per distinct image). */
	private static int countImageParts(Multipart multipart) throws Exception {
		int images = 0;
		for (int i = 0; i < multipart.getCount(); i++) {
			BodyPart part = multipart.getBodyPart(i);
			Object content = part.getContent();
			if (content instanceof Multipart inner) {
				images += countImageParts(inner);
			} else if (part.getContentType() != null && part.getContentType().startsWith("image/")) {
				images++;
			}
		}
		return images;
	}

	/** Structure dump for the issue report: type tree with part counts. */
	private static String dumpStructure(Multipart multipart) throws Exception {
		StringBuilder sb = new StringBuilder(multipart.getContentType());
		int semicolon = sb.indexOf(";");
		if (semicolon >= 0) {
			sb.setLength(semicolon);
		}
		sb.append("[").append(multipart.getCount()).append("]{");
		for (int i = 0; i < multipart.getCount(); i++) {
			BodyPart part = multipart.getBodyPart(i);
			Object content = part.getContent();
			if (i > 0) {
				sb.append(", ");
			}
			if (content instanceof Multipart inner) {
				sb.append(dumpStructure(inner));
			} else {
				String type = part.getContentType();
				int param = type.indexOf(';');
				sb.append(param >= 0 ? type.substring(0, param) : type);
			}
		}
		sb.append("}");
		return sb.toString();
	}

	// --- related wrap + photo dedupe: the classic alternative shape ------------

	@Test
	@DisplayName("alternative(plain, html) with marks in both parts, cid photo: alternative(plain, related(html, photo)), ONE photo part, ref === Content-ID (since 1.4.1)")
	void alternativeShapeWrapsHtmlWithPhotoIntoRelated() throws Exception {
		writeTemplate("sig.txt", "T:${ldap.displayName}");
		writeTemplate("sig.html", "<p>${ldap.displayName}</p><img src=\"cid:${photoCid}\">");
		MilterHandlerProperties properties = properties();
		properties.setPhotoMode("cid");
		TemplateApplier applier = applier(properties, mail -> photoUser());

		MimeMessage message = plainHtmlMessage("hi sig#sig#sig", "<html><body>hi sig#sig#sig</body></html>");
		Multipart before = (Multipart) message.getContent();
		System.out.println("[related-wrap] structure BEFORE: " + dumpStructure(before));
		applier.applyTemplate(message);

		Multipart root = (Multipart) message.getContent();
		System.out.println("[related-wrap] structure AFTER:  " + dumpStructure(root));

		assertTrue(root.getContentType().startsWith("multipart/alternative"),
				"root must stay multipart/alternative; got " + root.getContentType());
		assertEquals(2, root.getCount(), "plain part + related subtree expected");

		BodyPart plainPart = root.getBodyPart(0);
		assertTrue(plainPart.getContentType().startsWith("text/plain"),
				"plain part first; got " + plainPart.getContentType());
		String plain = plainPart.getContent().toString();
		assertTrue(plain.contains("T:Foto Fränzi"), "txt template must render; body: " + plain);
		assertFalse(plain.contains("cid:"), "plain part must not reference images; body: " + plain);

		BodyPart relatedBranch = root.getBodyPart(1);
		assertTrue(relatedBranch.getContentType().startsWith(MULTIPART_RELATED),
				"html must sit in multipart/related; got " + relatedBranch.getContentType());
		Multipart related = (Multipart) relatedBranch.getContent();
		assertEquals(2, related.getCount(), "html part + photo part inside related");

		BodyPart htmlPart = related.getBodyPart(0);
		assertTrue(htmlPart.getContentType().startsWith("text/html"),
				"html first inside related (RFC 2387 root); got " + htmlPart.getContentType());
		String html = htmlPart.getContent().toString();
		assertTrue(html.contains("Foto Fränzi"), "html template must render; body: " + html);

		BodyPart photoPart = related.getBodyPart(1);
		assertTrue(photoPart.getContentType().startsWith("image/jpeg"),
				"photo part expected image/jpeg; got " + photoPart.getContentType());
		assertEquals("inline", photoPart.getDisposition(), "photo part must be Content-Disposition: inline");
		String[] contentIdHeaders = photoPart.getHeader("Content-ID");
		assertTrue(contentIdHeaders != null && contentIdHeaders.length == 1, "exactly one Content-ID expected");

		// direct two-string comparison: rendered ref against the
		// part header after <>-trim — never reconstructed.
		String photoCidRef = cidValueOf(html);
		assertEquals(photoCidRef, unbracketed(contentIdHeaders[0]),
				"html cid: reference must exactly equal the part Content-ID after <>-trim; ref: " + photoCidRef);

		assertEquals(1, countImageParts(root), "exactly ONE photo part in the whole tree (dedupe across marks)");
	}

	@Test
	@DisplayName("both parts reference the photo: dedupe shares ONE CID — both cid: refs equal, photo only inside the html related")
	void bothMarksShareOnePhotoCid() throws Exception {
		writeTemplate("sig.txt", "T:${ldap.displayName} P:cid:${photoCid}");
		writeTemplate("sig.html", "<p>${ldap.displayName}</p><img src=\"cid:${photoCid}\">");
		MilterHandlerProperties properties = properties();
		properties.setPhotoMode("cid");
		TemplateApplier applier = applier(properties, mail -> photoUser());

		MimeMessage message = plainHtmlMessage("hi sig#sig#sig", "<html><body>hi sig#sig#sig</body></html>");
		applier.applyTemplate(message);

		Multipart root = (Multipart) message.getContent();
		assertEquals(2, root.getCount(), "plain + related expected at the root");

		String plain = root.getBodyPart(0).getContent().toString();
		BodyPart relatedBranch = root.getBodyPart(1);
		assertTrue(relatedBranch.getContentType().startsWith(MULTIPART_RELATED),
				"the html part (not the plain part) must be wrapped; got " + relatedBranch.getContentType());
		Multipart related = (Multipart) relatedBranch.getContent();
		String html = related.getBodyPart(0).getContent().toString();

		// dedupe: BOTH rendered references carry the SAME cid value
		assertEquals(cidValueOf(plain), cidValueOf(html),
				"both mark replacements must reference the SAME photo CID (one part per image per mail)");
		assertEquals(2, related.getCount(), "html part + ONE photo part inside related");
		assertEquals(cidValueOf(html), unbracketed(related.getBodyPart(1).getHeader("Content-ID")[0]),
				"the shared reference must equal the single part's Content-ID after <>-trim");
		assertEquals(1, countImageParts(root), "exactly ONE photo part in the whole tree");
	}

	// --- compatibility: structures without inline parts stay exact -------------

	@Test
	@DisplayName("dataurl mode with photo and marks in plain+html: structure stays EXACTLY alternative(plain, html), no related, no image part")
	void dataurlModeKeepsStructureExactly() throws Exception {
		writeTemplate("sig.txt", "T:${ldap.displayName}");
		writeTemplate("sig.html", "<p>${ldap.displayName}</p>");
		MilterHandlerProperties properties = properties();
		properties.setPhotoMode("dataurl");
		TemplateApplier applier = applier(properties, mail -> photoUser());

		MimeMessage message = plainHtmlMessage("hi sig#sig#sig", "<html><body>hi sig#sig#sig</body></html>");
		applier.applyTemplate(message);

		Multipart root = (Multipart) message.getContent();
		assertTrue(root.getContentType().startsWith("multipart/alternative"),
				"root must stay multipart/alternative; got " + root.getContentType());
		assertEquals(2, root.getCount(), "plain + html, nothing added");
		assertTrue(root.getBodyPart(0).getContentType().startsWith("text/plain"), "plain first");
		assertTrue(root.getBodyPart(1).getContentType().startsWith("text/html"),
				"html stays a plain sibling — no related subtree; got " + root.getBodyPart(1).getContentType());
		assertEquals(0, countImageParts(root), "no image part in dataurl mode");
	}

	@Test
	@DisplayName("mixed(alternative(plain, html), attachment) with cid photo: attachment stays a sibling, related wraps only the html")
	void mixedWithRealAttachmentKeepsAttachmentSibling() throws Exception {
		writeTemplate("sig.txt", "T:${ldap.displayName}");
		writeTemplate("sig.html", "<p>${ldap.displayName}</p><img src=\"cid:${photoCid}\">");
		MilterHandlerProperties properties = properties();
		properties.setPhotoMode("cid");
		TemplateApplier applier = applier(properties, mail -> photoUser());

		MimeMessage message = new MimeMessage(jakarta.mail.Session.getInstance(new Properties()));
		MimeMultipart mixed = new MimeMultipart("mixed");
		BodyPart alternativeBranch = new MimeBodyPart();
		alternativeBranch.setContent(plainHtmlMessage("hi sig#sig#sig", "<html><body>hi sig#sig#sig</body></html>")
				.getContent(), "multipart/alternative");
		BodyPart pdfPart = new MimeBodyPart();
		pdfPart.setContent("%fake-pdf", "application/pdf");
		pdfPart.setDisposition(jakarta.mail.Part.ATTACHMENT);
		mixed.addBodyPart(alternativeBranch);
		mixed.addBodyPart(pdfPart);
		message.setContent(mixed);
		message.saveChanges();

		applier.applyTemplate(message);

		Multipart root = (Multipart) message.getContent();
		assertTrue(root.getContentType().startsWith("multipart/mixed"),
				"root must stay multipart/mixed; got " + root.getContentType());
		assertEquals(2, root.getCount(), "alternative branch + pdf attachment, nothing added or moved");

		Multipart alternative = (Multipart) root.getBodyPart(0).getContent();
		assertEquals(2, alternative.getCount(), "plain + related inside the alternative");
		assertTrue(alternative.getBodyPart(1).getContentType().startsWith(MULTIPART_RELATED),
				"html wrapped in related inside the alternative");

		BodyPart pdf = root.getBodyPart(1);
		assertTrue(pdf.getContentType().startsWith("application/pdf"),
				"the real attachment must stay untouched at the mixed root; got " + pdf.getContentType());
		assertEquals("%fake-pdf", pdf.getContent().toString(), "attachment content unchanged");
		assertEquals(1, countImageParts(root), "exactly ONE photo part in the whole tree");
	}

	// --- string body path: unchanged 1.4.0 related wrap ------------------------

	@Test
	@DisplayName("string body with cid photo: still multipart/related(body, photo), ref === Content-ID (path unchanged)")
	void stringBodyKeepsRelatedWrap() throws Exception {
		writeTemplate("sig.html", "<p>${ldap.displayName}</p><img src=\"cid:${photoCid}\">");
		MilterHandlerProperties properties = properties();
		properties.setPhotoMode("cid");
		TemplateApplier applier = applier(properties, mail -> photoUser());

		MimeMessage message = new MimeMessage(jakarta.mail.Session.getInstance(new Properties()));
		message.setContent("<html><body>hi sig#sig#sig</body></html>", "text/html; charset=UTF-8");
		message.saveChanges();
		applier.applyTemplate(message);

		Multipart related = (Multipart) message.getContent();
		assertTrue(related.getContentType().startsWith(MULTIPART_RELATED),
				"string body wraps into multipart/related as before; got " + related.getContentType());
		assertEquals(2, related.getCount(), "body part + photo part");

		String html = related.getBodyPart(0).getContent().toString();
		assertTrue(html.contains("Foto Fränzi"), "template must render; body: " + html);
		assertEquals(cidValueOf(html), unbracketed(related.getBodyPart(1).getHeader("Content-ID")[0]),
				"cid reference must equal the photo part Content-ID after <>-trim");
	}

	// --- per-template override path: dataurl override stays part-less ------------

	@Test
	@DisplayName("per-template photo-mode override to dataurl (override path): no part, no related, while the global cid template wraps")
	void perTemplateDataurlOverrideStaysUnchanged() throws Exception {
		writeTemplate("override.html", "<p>${ldap.displayName}</p>");
		writeTemplate("sig.html", "<p>${ldap.displayName}</p><img src=\"cid:${photoCid}\">");
		MilterHandlerProperties properties = properties();
		properties.setPhotoMode("cid");
		properties.getPhotoModeOverrides().put("override", "dataurl");

		// override template: no part, no related — structure unchanged
		TemplateApplier overrideApplier = applier(properties, mail -> photoUser());
		MimeMessage overrideMessage = plainHtmlMessage("(no mark in this plain)", "<html><body>hi sig#override#sig</body></html>");
		overrideApplier.applyTemplate(overrideMessage);
		Multipart overrideRoot = (Multipart) overrideMessage.getContent();
		assertEquals(2, overrideRoot.getCount(), "plain + html stay as they are, nothing added");
		assertTrue(overrideRoot.getBodyPart(0).getContentType().startsWith("text/plain"), "plain first");
		assertTrue(overrideRoot.getBodyPart(1).getContentType().startsWith("text/html"),
				"no related subtree for the dataurl override; got " + overrideRoot.getBodyPart(1).getContentType());
		assertEquals(0, countImageParts(overrideRoot), "no image part for the dataurl override");

		// global cid template (fresh applier, one per message as in production): wraps
		TemplateApplier sigApplier = applier(properties, mail -> photoUser());
		MimeMessage sigMessage = plainHtmlMessage("(no mark in this plain)", "<html><body>hi sig#sig#sig</body></html>");
		sigApplier.applyTemplate(sigMessage);
		Multipart sigRoot = (Multipart) sigMessage.getContent();
		assertEquals(2, sigRoot.getCount(), "plain stays, html branch wraps");
		assertTrue(sigRoot.getBodyPart(1).getContentType().startsWith(MULTIPART_RELATED),
				"the global cid template must wrap its html into related; got "
						+ sigRoot.getBodyPart(1).getContentType());
	}

	// --- pre-existing related: append instead of nesting -------------------------

	@Test
	@DisplayName("html already inside multipart/related (sender inline image): pending parts are APPENDED, no nested related")
	void preExistingRelatedGetsPartsAppended() throws Exception {
		writeTemplate("sig.html", "<p>${ldap.displayName}</p><img src=\"cid:${photoCid}\">");
		MilterHandlerProperties properties = properties();
		properties.setPhotoMode("cid");
		TemplateApplier applier = applier(properties, mail -> photoUser());

		MimeMessage message = new MimeMessage(jakarta.mail.Session.getInstance(new Properties()));
		MimeMultipart related = new MimeMultipart("related");
		BodyPart htmlPart = new MimeBodyPart();
		htmlPart.setContent("<html><body>hi sig#sig#sig</body></html>", "text/html; charset=UTF-8");
		BodyPart senderImage = new MimeBodyPart();
		senderImage.setContent(JPEG, "image/jpeg");
		senderImage.setHeader("Content-ID", "<sender-image@example.invalid>");
		related.addBodyPart(htmlPart);
		related.addBodyPart(senderImage);
		message.setContent(related);
		message.saveChanges();

		applier.applyTemplate(message);

		Multipart root = (Multipart) message.getContent();
		assertTrue(root.getContentType().startsWith(MULTIPART_RELATED),
				"root stays the sender's multipart/related; got " + root.getContentType());
		assertEquals(3, root.getCount(), "html + sender image + appended photo — no nested related");

		BodyPart sender = root.getBodyPart(1);
		assertEquals("<sender-image@example.invalid>", sender.getHeader("Content-ID")[0],
				"the sender's image part must stay untouched");
		BodyPart photo = root.getBodyPart(2);
		String html = root.getBodyPart(0).getContent().toString();
		assertEquals(cidValueOf(html), unbracketed(photo.getHeader("Content-ID")[0]),
				"photo reference must equal the appended part's Content-ID after <>-trim");
	}
}
