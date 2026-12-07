package at.universalnet.signature;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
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
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;

/**
 * Unit tests for the photo CID mode (Issue #5): photoCid placeholder in the
 * data model, the photo MIME part with its Content-ID in the message
 * multipart, the dataurl/none/cid mode configuration including the
 * per-template override precedence, and the fallbacks (no photo -> no
 * part, empty placeholder; dataurl/none -> unchanged structure).
 *
 * Since Issue #8 the rendered {@code src="cid:${photoCid}"} reference is
 * compared DIRECTLY against the photo part's Content-ID after
 * {@code <>}-trim (Horde/Nextcloud Mail semantics) — no reconstruction by
 * appending the domain, which had let the missing-domain defect pass
 * green here.
 *
 * A tiny but REAL jpeg byte sequence feeds the photo attributes — real
 * enough for the Tika detector to report image/jpeg.
 */
class PhotoCidTest {

	private static final String MARK = "sig#(?<template>[^#]*)(#(?<mailAddress>[^#]*))?#sig";

	/** Minimal JPEG: SOI + APP0/JFIF header + EOI — detected as image/jpeg. */
	private static final byte[] JPEG = { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10, 0x4A, 0x46,
			0x49, 0x46, 0x00, 0x01, 0x01, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00, (byte) 0xFF, (byte) 0xD9 };

	/** Content-ID domain of every generated CID (SignaturePhotoService.CID_DOMAIN). */
	private static final String CID_DOMAIN = "signature.jilter";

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
		// ToDataUrlMethod with its BLOBService wired the way Spring does it
		// (jakarta inject field) — a bare new ToDataUrlMethod() has no
		// blobService and would NPE on the first template call.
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

	/** BLOBService with the production Tika default detector. */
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

	private ActiveDirectoryUser noPhotoUser() {
		ActiveDirectoryUser user = new ActiveDirectoryUser();
		user.setDisplayName("Ohne Foto");
		return user;
	}

	private MimeMessage htmlMessage(String body) throws Exception {
		MimeMessage message = new MimeMessage(jakarta.mail.Session.getInstance(new Properties()));
		MimeMultipart alternative = new MimeMultipart("alternative");
		BodyPart htmlPart = new jakarta.mail.internet.MimeBodyPart();
		htmlPart.setContent(body, "text/html; charset=UTF-8");
		alternative.addBodyPart(htmlPart);
		message.setContent(alternative);
		message.saveChanges();
		return message;
	}

	private void writeTemplate(String name, String content) throws IOException {
		Files.writeString(templateDir.resolve(name), content, StandardCharsets.UTF_8);
	}

	/**
	 * Content-ID header value after {@code <>}-trim — Horde/Nextcloud Mail
	 * semantics ({@code trim(header, '<>')}): the cid a mail client compares
	 * the rendered {@code cid:} reference against with a strict string
	 * equality (RFC 2392, Issue #8).
	 */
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

	// --- cid mode: photoCid in the model + photo part in the multipart -------

	@Test
	@DisplayName("cid mode with photo: photo part with Content-ID lands in the multipart; HTML cid: reference === part Content-ID after <>-trim (Issue #8)")
	void cidModeAddsPhotoPartToMultipart() throws Exception {
		writeTemplate("sig.html", "<p>${ldap.displayName}</p><img src=\"cid:${photoCid}\">");
		MilterHandlerProperties properties = properties();
		properties.setPhotoMode("cid");
		TemplateApplier applier = applier(properties, mail -> photoUser());

		MimeMessage message = htmlMessage("<html><body>hi sig#sig#sig</body></html>");
		applier.applyTemplate(message);

		// Since 1.4.1: the html branch wraps into multipart/related with the
		// photo part — no loose image part at the alternative root.
		Multipart root = (Multipart) message.getContent();
		assertTrue(root.getCount() == 1, "the single html branch expected, got " + root.getCount());
		BodyPart relatedBranch = root.getBodyPart(0);
		assertTrue(relatedBranch.getContentType().startsWith("multipart/related"),
				"photo part must sit in multipart/related with the html (since 1.4.1); got "
						+ relatedBranch.getContentType());
		Multipart related = (Multipart) relatedBranch.getContent();
		assertEquals(2, related.getCount(), "html part + photo part inside related");

		BodyPart htmlPart = related.getBodyPart(0);
		String html = htmlPart.getContent().toString();
		assertTrue(html.contains("Foto Fränzi"), "template must render with person data; body: " + html);
		assertTrue(!html.contains("${photoCid}"), "placeholder must be replaced; body: " + html);

		BodyPart photoPart = related.getBodyPart(1);
		assertTrue(photoPart.getContentType().startsWith("image/jpeg"),
				"photo part content type expected image/jpeg, got " + photoPart.getContentType());
		String[] contentIdHeaders = photoPart.getHeader("Content-ID");
		assertNotNull(contentIdHeaders, "photo part needs a Content-ID header");
		assertTrue(contentIdHeaders.length == 1, "exactly one Content-ID expected");
		String contentId = contentIdHeaders[0];
		assertTrue(contentId.startsWith("<signature-photo."), "Content-ID core expected; got " + contentId);
		assertTrue(contentId.endsWith("@" + CID_DOMAIN + ">"), "Content-ID domain expected; got " + contentId);
		assertEquals("inline", photoPart.getDisposition(), "photo part must be Content-Disposition: inline");

		// Issue #8: the DIRECT comparison of the rendered src="cid:..."
		// reference against the photo part's Content-ID after <>-trim —
		// the exact check Nextcloud Mail performs. No reconstruction by
		// appending the domain: that had let the missing-domain defect
		// pass green.
		String photoCidRef = photoCidRefOf(html);
		assertTrue(photoCidRef.endsWith("@" + CID_DOMAIN),
				"Issue #8: the rendered reference must carry the full Content-ID incl. domain; got " + photoCidRef);
		assertEquals(photoCidRef, unbracketed(contentId),
				"Issue #8: html cid: reference must exactly equal the part Content-ID after <>-trim; ref: "
						+ photoCidRef);
		assertTrue(html.contains("src=\"cid:" + photoCidRef + "\""),
				"the rendered img tag must carry the full cid reference; body: " + html);
	}

	/**
	 * Extracts the full {@code cid:…} reference from the rendered html —
	 * the source of truth of the template reference, exactly what a mail
	 * client sees after {@code cid:} (Issue #8: including the
	 * {@code @signature.jilter} domain).
	 */
	private static String photoCidRefOf(String html) {
		int start = html.indexOf("cid:signature-photo.");
		if (start < 0) {
			throw new AssertionError("no cid: reference rendered in body: " + html);
		}
		int end = start + "cid:".length();
		while (end < html.length()
				&& (Character.isLetterOrDigit(html.charAt(end)) || html.charAt(end) == '-'
						|| html.charAt(end) == '_' || html.charAt(end) == '.' || html.charAt(end) == '@')) {
			end++;
		}
		return html.substring(start + "cid:".length(), end);
	}

	// --- fallback: cid mode without photo --------------------------------------

	@Test
	@DisplayName("cid mode without photo: no photo part, empty photoCid placeholder")
	void cidModeWithoutPhotoAddsNoPart() throws Exception {
		writeTemplate("sig.html", "<p>${ldap.displayName}</p><img src=\"cid:${photoCid}\">");
		MilterHandlerProperties properties = properties();
		properties.setPhotoMode("cid");
		TemplateApplier applier = applier(properties, mail -> noPhotoUser());

		MimeMessage message = htmlMessage("<html><body>hi sig#sig#sig</body></html>");
		applier.applyTemplate(message);

		Multipart multipart = (Multipart) message.getContent();
		assertEquals(1, multipart.getCount(), "no photo part without a photo");
		String html = multipart.getBodyPart(0).getContent().toString();
		assertTrue(html.contains("src=\"cid:\""), "empty placeholder renders a dead reference; body: " + html);
		assertTrue(!html.contains("signature-photo."), "no cid generated without photo; body: " + html);
	}

	// --- default modes: structure unchanged -------------------------------------

	@Test
	@DisplayName("dataurl mode (default): no photo part, message structure unchanged")
	void dataurlDefaultKeepsStructure() throws Exception {
		writeTemplate("sig.html", "<p>${ldap.displayName}</p>");
		TemplateApplier applier = applier(properties(), mail -> photoUser());

		MimeMessage message = htmlMessage("<html><body>hi sig#sig#sig</body></html>");
		applier.applyTemplate(message);

		Multipart multipart = (Multipart) message.getContent();
		assertEquals(1, multipart.getCount(), "dataurl must not add parts");
	}

	@Test
	@DisplayName("dataurl mode: wrapped thumbnailPhoto via toDataUrl renders the data-URL (wrapper fix)")
	void dataurlWithWrappedThumbnailPhotoRendersDataUrl() throws Exception {
		writeTemplate("sig.html", "<img src=\"${toDataUrl(ldap.thumbnailPhoto)}\">");
		TemplateApplier applier = applier(properties(), mail -> photoUser());

		MimeMessage message = htmlMessage("<html><body>hi sig#sig#sig</body></html>");
		applier.applyTemplate(message);

		String html = ((Multipart) message.getContent()).getBodyPart(0).getContent().toString();
		assertTrue(html.contains("<img src=\"data:image/jpeg"), "data-URL expected; body: " + html);
	}

	// --- photo mode configuration precedence ------------------------------------

	@Test
	@DisplayName("per-template override template.photo-mode-overrides.<name> beats the global mode")
	void perTemplatePhotoModeOverridesGlobal() throws Exception {
		writeTemplate("sig.html", "<p>${ldap.displayName}</p>");
		writeTemplate("special.html", "<p>${ldap.displayName}</p><img src=\"cid:${photoCid}\">");
		MilterHandlerProperties properties = properties();
		properties.setPhotoMode("dataurl");
		properties.getPhotoModeOverrides().put("special", "cid");

		// special template -> cid -> photo part in a related wrap (fresh
		// applier, as the production code creates one applier per message)
		TemplateApplier applier = applier(properties, mail -> photoUser());
		MimeMessage specialMessage = htmlMessage("<html><body>hi sig#special#sig</body></html>");
		applier.applyTemplate(specialMessage);
		Multipart specialRoot = (Multipart) specialMessage.getContent();
		assertEquals(1, specialRoot.getCount(), "per-template cid override wraps the html branch (no loose part)");
		assertTrue(specialRoot.getBodyPart(0).getContentType().startsWith("multipart/related"),
				"the cid override must build related(html, photo); got "
						+ specialRoot.getBodyPart(0).getContentType());

		// plain template -> global dataurl -> unchanged structure
		TemplateApplier plainApplier = applier(properties, mail -> photoUser());
		MimeMessage plainMessage = htmlMessage("<html><body>hi sig#sig#sig</body></html>");
		plainApplier.applyTemplate(plainMessage);
		assertEquals(1, ((Multipart) plainMessage.getContent()).getCount(),
				"global dataurl must keep the structure unchanged");
	}

	@Test
	@DisplayName("none mode: photoCid placeholder stays empty even with a photo")
	void noneModeAddsNoPartDespitePhoto() throws Exception {
		writeTemplate("sig.html", "<p>${ldap.displayName}</p>");
		MilterHandlerProperties properties = properties();
		properties.setPhotoMode("none");
		TemplateApplier applier = applier(properties, mail -> photoUser());

		MimeMessage message = htmlMessage("<html><body>hi sig#sig#sig</body></html>");
		applier.applyTemplate(message);

		assertEquals(1, ((Multipart) message.getContent()).getCount(), "none mode must not add parts");
	}

	// --- effectivePhotoMode precedence unit --------------------------------------

	@Test
	@DisplayName("effectivePhotoMode: global default, per-template override, blank override falls back")
	void effectivePhotoModePrecedence() {
		MilterHandlerProperties properties = new MilterHandlerProperties();
		assertEquals("dataurl", properties.effectivePhotoMode("any"), "global default must be dataurl");
		properties.setPhotoMode("cid");
		assertEquals("cid", properties.effectivePhotoMode("any"), "global cid applies without override");
		properties.getPhotoModeOverrides().put("special", "none");
		assertEquals("none", properties.effectivePhotoMode("special"), "per-template override wins");
		assertEquals("cid", properties.effectivePhotoMode("other"), "other templates keep the global mode");
		properties.getPhotoModeOverrides().put("blank", "  ");
		assertEquals("cid", properties.effectivePhotoMode("blank"), "blank override falls back to global");
	}

	// --- SignaturePhotoService unit ------------------------------------------------

	@Test
	@DisplayName("photoCid format: signature-photo.<base64url>@signature.jilter; contentIdFor only wraps in <> (Issue #8)")
	void photoCidFormat() {
		SignaturePhotoService service = photoService();
		String photoCid = service.generatePhotoCid();
		assertTrue(photoCid.startsWith("signature-photo."), "prefix expected: " + photoCid);
		assertTrue(photoCid.endsWith("@" + CID_DOMAIN),
				"Issue #8: the domain is part of the placeholder value; got " + photoCid);
		assertEquals(("@" + CID_DOMAIN).length(), photoCid.length() - photoCid.replace("@" + CID_DOMAIN, "").length(),
				"exactly one domain suffix expected (no double append); got " + photoCid);
		assertTrue(photoCid.length() > "signature-photo.".length(), "random core expected: " + photoCid);
		String contentId = service.contentIdFor(photoCid);
		// Issue #8: contentIdFor ONLY wraps the value (which already carries
		// the domain) — no second domain append.
		assertEquals("<" + photoCid + ">", contentId,
				"Issue #8: contentIdFor wraps the full value in <>; got " + contentId);
	}

	@Test
	@DisplayName("extractPhoto: first photo attribute with data wins (thumbnailPhoto > jpegPhoto > photo), null without photo")
	void extractPhotoAttributeOrder() {
		SignaturePhotoService service = photoService();

		ActiveDirectoryUser adWithPhoto = new ActiveDirectoryUser();
		adWithPhoto.setThumbnailPhoto(JPEG);
		assertEquals(JPEG, service.extractPhoto(adWithPhoto), "thumbnailPhoto must win on the AD entry");

		ActiveDirectoryUser adWithoutPhoto = new ActiveDirectoryUser();
		assertNull(service.extractPhoto(adWithoutPhoto), "no photo attributes -> null");

		at.universalnet.ldap.api.main.entry.LdapMailAccount ldapAccount =
				new at.universalnet.ldap.api.main.entry.LdapMailAccount();
		ldapAccount.setJpegPhoto(JPEG);
		assertEquals(JPEG, service.extractPhoto(ldapAccount), "jpegPhoto must win on the LDAP entry");
	}
}
