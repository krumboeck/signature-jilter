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
import jakarta.mail.Part;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;

/**
 * Unit tests for the plain-only photo contract (since 1.4.2): when the mark
 * is replaced ONLY in text/plain — a plain root part or a multipart
 * without any html branch — cid photo mode must NOT build a photo MIME
 * part at all. text/plain can never reference a Content-ID, so such a
 * part is per definitionem orphaned and shows up as the only visible
 * "attachment" in the recipient client.
 *
 * The plain signature has no photo — like the old dataurl behaviour,
 * where no image ever appeared in plain. Structures with an html branch
 * keep the 1.4.1 behaviour (photo part inside multipart/related).
 *
 * Contracts:
 * <ul>
 * <li>(a) plain-only mail (plain root AND multipart without html branch)
 * with mark and cid photo mode: NO photo part, the structure does not
 * even become multipart — the message stays exactly what it was,</li>
 * <li>(b) multipart/alternative with marks in plain+html: ONE photo part
 * in related(html, photo) — the 1.4.1 behaviour unchanged,</li>
 * <li>(c) multipart/mixed(plain, real attachment) with the mark in the
 * plain: photo stays away, the real attachment stays untouched,</li>
 * <li>(d) html-only mail: photo part + related wrap as in 1.4.1,</li>
 * <li>(e) the per-template dataurl override path stays part-less.</li>
 * </ul>
 */
class PlainOnlyPhotoTest {

	private static final String MARK = "sig#(?<template>[^#]*)(#(?<mailAddress>[^#]*))?#sig";

	/** Minimal JPEG: SOI + APP0/JFIF header + EOI — detected as image/jpeg. */
	private static final byte[] JPEG = { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10, 0x4A, 0x46,
		0x49, 0x46, 0x00, 0x01, 0x01, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00, (byte) 0xFF, (byte) 0xD9 };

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

	private void writeTemplate(String name, String content) throws IOException {
		Files.writeString(templateDir.resolve(name), content, StandardCharsets.UTF_8);
	}

	/** A message whose whole body is ONE text/plain string part (no multipart). */
	private MimeMessage plainStringMessage(String body) throws Exception {
		MimeMessage message = new MimeMessage(jakarta.mail.Session.getInstance(new Properties()));
		message.setContent(body, "text/plain; charset=UTF-8");
		message.saveChanges();
		return message;
	}

	/** multipart/mixed(plain, attachment) — the mark sits in the plain branch only. */
	private MimeMessage mixedPlainWithAttachment(String plain) throws Exception {
		MimeMessage message = new MimeMessage(jakarta.mail.Session.getInstance(new Properties()));
		MimeMultipart mixed = new MimeMultipart("mixed");
		BodyPart plainPart = new MimeBodyPart();
		plainPart.setContent(plain, "text/plain; charset=UTF-8");
		BodyPart pdfPart = new MimeBodyPart();
		pdfPart.setContent("%fake-pdf", "application/pdf");
		pdfPart.setDisposition(Part.ATTACHMENT);
		mixed.addBodyPart(plainPart);
		mixed.addBodyPart(pdfPart);
		message.setContent(mixed);
		message.saveChanges();
		return message;
	}

	/** multipart/alternative(plain, html) with marks in BOTH branches. */
	private MimeMessage alternativeMessage(String plain, String html) throws Exception {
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

	/** Whether the message body is a Multipart at all (structure change check). */
	private static boolean isMultipart(MimeMessage message) throws Exception {
		return message.getContent() instanceof Multipart;
	}

	/** Counts image/* parts anywhere in the tree. */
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

	// --- (a) plain-only: no photo part, structure untouched --------------------

	@Test
	@DisplayName("plain string body with mark, cid photo: NO photo part, message stays simple text/plain — never becomes multipart (since 1.4.2)")
	void plainStringBodyWithMarkBuildsNoPhotoPart() throws Exception {
		writeTemplate("sig.txt", "T:${ldap.displayName}");
		MilterHandlerProperties properties = properties();
		properties.setPhotoMode("cid");
		TemplateApplier applier = applier(properties, mail -> photoUser());

		MimeMessage message = plainStringMessage("hi sig#sig#sig");
		applier.applyTemplate(message);

		assertFalse(isMultipart(message),
				"the plain message must NOT become multipart (no photo part, no related wrap)");
		assertTrue(message.getContentType().startsWith("text/plain"),
				"content type must stay text/plain; got " + message.getContentType());
		String body = message.getContent().toString();
		assertTrue(body.contains("T:Foto Fränzi"), "txt template must render; body: " + body);
		assertFalse(body.contains("signature-photo."), "no photo CID may leak into the plain body; body: " + body);
	}

	@Test
	@DisplayName("multipart/mixed(plain, attachment) without html branch, mark in plain, cid photo: photo stays away, real attachment stays (since 1.4.2)")
	void mixedPlainOnlyWithMarkBuildsNoPhotoPart() throws Exception {
		writeTemplate("sig.txt", "T:${ldap.displayName}");
		MilterHandlerProperties properties = properties();
		properties.setPhotoMode("cid");
		TemplateApplier applier = applier(properties, mail -> photoUser());

		MimeMessage message = mixedPlainWithAttachment("hi sig#sig#sig");
		applier.applyTemplate(message);

		Multipart root = (Multipart) message.getContent();
		assertTrue(root.getContentType().startsWith("multipart/mixed"),
				"root must stay multipart/mixed; got " + root.getContentType());
		assertEquals(2, root.getCount(), "plain + attachment — no photo part added");
		assertEquals(0, countImageParts(root), "no photo part anywhere (plain cannot reference it)");

		BodyPart plainPart = root.getBodyPart(0);
		assertTrue(plainPart.getContentType().startsWith("text/plain"), "plain first; got " + plainPart.getContentType());
		String plain = plainPart.getContent().toString();
		assertTrue(plain.contains("T:Foto Fränzi"), "txt template must render; body: " + plain);
		assertFalse(plain.contains("cid:"), "plain part must not reference images; body: " + plain);

		BodyPart pdf = root.getBodyPart(1);
		assertTrue(pdf.getContentType().startsWith("application/pdf"),
				"the real attachment must stay; got " + pdf.getContentType());
		assertEquals("%fake-pdf", pdf.getContent().toString(), "attachment content unchanged");
	}

	// --- (b) alternative with html branch: 1.4.1 behaviour unchanged ------------

	@Test
	@DisplayName("alternative(plain, html) with marks in both, cid photo: ONE photo part in related(html, photo) — 1.4.1 unchanged (since 1.4.2)")
	void alternativeWithHtmlKeepsPhotoPart() throws Exception {
		writeTemplate("sig.txt", "T:${ldap.displayName}");
		writeTemplate("sig.html", "<p>${ldap.displayName}</p><img src=\"cid:${photoCid}\">");
		MilterHandlerProperties properties = properties();
		properties.setPhotoMode("cid");
		TemplateApplier applier = applier(properties, mail -> photoUser());

		MimeMessage message = alternativeMessage("hi sig#sig#sig", "<html><body>hi sig#sig#sig</body></html>");
		applier.applyTemplate(message);

		Multipart root = (Multipart) message.getContent();
		assertTrue(root.getContentType().startsWith("multipart/alternative"),
				"root must stay multipart/alternative; got " + root.getContentType());
		assertEquals(2, root.getCount(), "plain + related subtree");
		assertTrue(root.getBodyPart(1).getContentType().startsWith("multipart/related"),
				"html wrapped in related (1.4.1); got " + root.getBodyPart(1).getContentType());
		Multipart related = (Multipart) root.getBodyPart(1).getContent();
		assertEquals(2, related.getCount(), "html part + photo part inside related");
		assertTrue(related.getBodyPart(1).getContentType().startsWith("image/jpeg"),
				"photo part expected image/jpeg; got " + related.getBodyPart(1).getContentType());
		assertEquals(1, countImageParts(root), "exactly ONE photo part in the whole tree");

		String plain = root.getBodyPart(0).getContent().toString();
		assertTrue(plain.contains("T:Foto Fränzi"), "txt template must render in the plain branch; body: " + plain);
	}

	// --- (d) html-only: photo part + related as in 1.4.1 -------------------------

	@Test
	@DisplayName("html-only mail with mark, cid photo: photo part inside multipart/related — 1.4.1 unchanged (since 1.4.2)")
	void htmlOnlyMailKeepsPhotoPart() throws Exception {
		writeTemplate("sig.html", "<p>${ldap.displayName}</p><img src=\"cid:${photoCid}\">");
		MilterHandlerProperties properties = properties();
		properties.setPhotoMode("cid");
		TemplateApplier applier = applier(properties, mail -> photoUser());

		MimeMessage message = new MimeMessage(jakarta.mail.Session.getInstance(new Properties()));
		MimeMultipart alternative = new MimeMultipart("alternative");
		BodyPart htmlPart = new MimeBodyPart();
		htmlPart.setContent("<html><body>hi sig#sig#sig</body></html>", "text/html; charset=UTF-8");
		alternative.addBodyPart(htmlPart);
		message.setContent(alternative);
		message.saveChanges();

		applier.applyTemplate(message);

		Multipart root = (Multipart) message.getContent();
		assertEquals(1, root.getCount(), "single html branch");
		assertTrue(root.getBodyPart(0).getContentType().startsWith("multipart/related"),
				"html wraps into related with the photo (1.4.1); got " + root.getBodyPart(0).getContentType());
		Multipart related = (Multipart) root.getBodyPart(0).getContent();
		assertEquals(2, related.getCount(), "html + photo inside related");
		assertEquals(1, countImageParts(root), "exactly ONE photo part");
	}

	// --- (e) per-template dataurl override: part-less as before -------------------

	@Test
	@DisplayName("per-template dataurl override (override path) with mark in plain-only: still no part, no structure change (since 1.4.2)")
	void dataurlOverridePlainOnlyStaysUnchanged() throws Exception {
		writeTemplate("override.txt", "T:${ldap.displayName}");
		MilterHandlerProperties properties = properties();
		properties.setPhotoMode("cid");
		properties.getPhotoModeOverrides().put("override", "dataurl");
		TemplateApplier applier = applier(properties, mail -> photoUser());

		MimeMessage message = plainStringMessage("hi sig#override#sig");
		applier.applyTemplate(message);

		assertFalse(isMultipart(message), "dataurl override must not make the plain message multipart");
		String body = message.getContent().toString();
		assertTrue(body.contains("T:Foto Fränzi"), "txt template must render; body: " + body);
		assertFalse(body.contains("cid:"), "no cid reference in dataurl mode; body: " + body);
	}
}
