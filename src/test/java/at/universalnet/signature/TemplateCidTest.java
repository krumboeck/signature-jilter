package at.universalnet.signature;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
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
import at.universalnet.signature.service.TemplateCidMethod;
import at.universalnet.signature.service.ToDataUrlMethod;
import freemarker.template.Configuration;
import jakarta.mail.BodyPart;
import jakarta.mail.Multipart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;

/**
 * Tests for the template directory CID method (Issue #6): a real FreeMarker
 * render through the TemplateApplier embeds a file from the template
 * directory as MIME part with a generated Content-ID; the mark's rendered
 * {@code src="cid:..."} reference matches the part's Content-ID header.
 *
 * Since Issue #8 the reference is compared DIRECTLY against the part's
 * Content-ID after {@code <>}-trim (Horde/Nextcloud Mail semantics) — no
 * reconstruction by appending the domain, which had let the missing-domain
 * defect pass green here.
 *
 * The embedded test image is a real (avoiding synthetic entirely, see
 * test resources template-cid/) icon-sized PNG written into the per-test
 * template directory.
 */
class TemplateCidTest {

	private static final String MARK = "sig#(?<template>[^#]*)(#(?<mailAddress>[^#]*))?#sig";

	/** Test resource PNG (real bytes for the Tika detection). */
	private static final String TEST_PNG_RESOURCE = "/template-cid/logo.png";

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

	private static BLOBService tikaBlobService() {
		try {
			return new BLOBServiceImpl(new org.apache.tika.config.TikaConfig().getDetector());
		} catch (Exception e) {
			throw new IllegalStateException("Tika detector unavailable", e);
		}
	}

	private TemplateApplier applier(MilterHandlerProperties properties,
			PersonAttributeResolverService resolver) throws IOException {
		TemplateApplier applier = new TemplateApplier(properties, "none", resolver,
				freemarkerConfig(), new ToDataUrlMethod(),
				new TemplatePathResolver(templateDir.toString(), ""),
				new SignaturePhotoService(tikaBlobService()));
		applier.bindMessage("sender@example.com", "example.com");
		return applier;
	}

	private ActiveDirectoryUser user() {
		ActiveDirectoryUser user = new ActiveDirectoryUser();
		user.setDisplayName("Template Tester");
		return user;
	}

	/** Copies the test PNG from the classpath into the template directory. */
	private void writeLogoFile() throws IOException {
		try (InputStream in = getClass().getResourceAsStream(TEST_PNG_RESOURCE)) {
			assertNotNull(in, "test resource " + TEST_PNG_RESOURCE + " must exist");
			Files.copy(in, templateDir.resolve("logo.png"));
		}
	}

	private void writeTemplate(String name, String content) throws IOException {
		Files.writeString(templateDir.resolve(name), content, StandardCharsets.UTF_8);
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

	/**
	 * Extracts the full {@code cid:…} value from the rendered html — the
	 * source of truth of the template reference, exactly what a mail client
	 * sees after {@code cid:} (Issue #8: including the
	 * {@code @signature.jilter} domain).
	 */
	private static String cidValueOf(String html) {
		int start = html.indexOf("cid:template-image.");
		if (start < 0) {
			throw new AssertionError("no cid: reference rendered in body: " + html);
		}
		int end = start + "cid:".length();
		while (end < html.length()
				&& html.charAt(end) != '"'
				&& html.charAt(end) != '\''
				&& html.charAt(end) != '<'
				&& html.charAt(end) != '>'
				&& !Character.isWhitespace(html.charAt(end))) {
			end++;
		}
		return html.substring(start + "cid:".length(), end);
	}

	/**
	 * Content-ID header value after {@code <>}-trim — Horde/Nextcloud Mail
	 * semantics ({@code trim(header, '<>')}): the cid a mail client compares
	 * the rendered {@code cid:} reference against with a strict
	 * string equality (RFC 2392, Issue #8).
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

	// --- tests -----------------------------------------------------------------

	@Test
	@DisplayName("cid() embeds the logo as MIME part; HTML cid: reference === part Content-ID after <>-trim (Issue #8 exact match)")
	void cidEmbedsTemplateFileAsPart() throws Exception {
		writeLogoFile();
		writeTemplate("sig.html",
				"<p>${ldap.displayName}</p><img src=\"cid:${cid('logo.png')}\">");
		MilterHandlerProperties properties = properties();
		TemplateApplier applier = applier(properties, mail -> user());

		MimeMessage message = htmlMessage("<html><body>hi sig#sig#sig</body></html>");
		applier.applyTemplate(message);

		// Since 1.4.1: the html branch wraps into multipart/related with the
		// logo part — html + logo inside, nothing loose at the root.
		Multipart root = (Multipart) message.getContent();
		assertEquals(1, root.getCount(), "the single html branch expected, got " + root.getCount());
		BodyPart relatedBranch = root.getBodyPart(0);
		assertTrue(relatedBranch.getContentType().startsWith("multipart/related"),
				"logo part must sit in multipart/related with the html (since 1.4.1); got "
						+ relatedBranch.getContentType());
		Multipart multipart = (Multipart) relatedBranch.getContent();
		assertEquals(2, multipart.getCount(), "html part + logo part inside related");

		BodyPart htmlPart = multipart.getBodyPart(0);
		String html = htmlPart.getContent().toString();
		assertTrue(html.contains("Template Tester"), "template must render with person data; body: " + html);
		assertFalse(html.contains("${cid"), "cid() call must be evaluated; body: " + html);

		BodyPart logoPart = multipart.getBodyPart(1);
		String htmlCidValue = cidValueOf(html);
		assertTrue(logoPart.getContentType().startsWith("image/png"),
				"logo part type expected image/png, got " + logoPart.getContentType());
		String[] contentIdHeaders = logoPart.getHeader("Content-ID");
		assertNotNull(contentIdHeaders, "logo part needs a Content-ID header");
		assertEquals(1, contentIdHeaders.length);
		String contentId = contentIdHeaders[0];
		assertTrue(contentId.startsWith("<template-image.logo.png."),
				"Content-ID core prefix expected; got " + contentId);
		assertTrue(contentId.endsWith("@" + CID_DOMAIN + ">"),
				"Content-ID domain expected; got " + contentId);
		assertTrue(htmlCidValue.endsWith("@" + CID_DOMAIN),
				"Issue #8: the rendered reference must carry the full Content-ID incl. domain; got " + htmlCidValue);
		// Issue #8: the DIRECT comparison of the html reference against the
		// part's Content-ID after <>-trim — the exact check Nextcloud Mail
		// performs. No reconstruction by appending the domain: that had let
		// the missing-domain defect pass green.
		assertEquals(htmlCidValue, unbracketed(contentId),
				"Issue #8: html cid: reference must exactly equal the part Content-ID after <>-trim; ref: "
						+ htmlCidValue);
		assertEquals("inline", logoPart.getDisposition(), "logo part must be Content-Disposition: inline");
	}

	@Test
	@DisplayName("cid() deduplicates: same file in one mail = one part, same CID value, matching part header (across two marks)")
	void cidDeduplicatesAcrossParts() throws Exception {
		writeLogoFile();
		// The template uses cid() twice; the same file must embed once.
		writeTemplate("sig.html",
				"<img src=\"cid:${cid('logo.png')}\"><img src=\"cid:${cid('logo.png')}\">");
		MilterHandlerProperties properties = properties();
		TemplateApplier applier = applier(properties, mail -> user());

		// A multipart/alternative with TWO marks renders the template twice.
		MimeMessage message = new MimeMessage(jakarta.mail.Session.getInstance(new Properties()));
		MimeMultipart alternative = new MimeMultipart("alternative");
		BodyPart htmlPart = new jakarta.mail.internet.MimeBodyPart();
		htmlPart.setContent("<html><body>one sig#sig#sig</body></html>", "text/html; charset=UTF-8");
		BodyPart htmlPart2 = new jakarta.mail.internet.MimeBodyPart();
		htmlPart2.setContent("<html><body>two sig#sig#sig</body></html>", "text/html; charset=UTF-8");
		alternative.addBodyPart(htmlPart);
		alternative.addBodyPart(htmlPart2);
		message.setContent(alternative);
		message.saveChanges();

		applier.applyTemplate(message);

		// Since 1.4.1: both html parts are rendered parts; the first wraps
		// into multipart/related(html, logo) — the deduplicated logo part
		// sits inside that related, the second html branch carries the
		// same CID reference (the invariant below proves it matches).
		Multipart root = (Multipart) message.getContent();
		assertEquals(2, root.getCount(), "two html branches expected at the alternative root");
		BodyPart relatedBranch = root.getBodyPart(0);
		assertTrue(relatedBranch.getContentType().startsWith("multipart/related"),
				"the first rendered html must be wrapped in multipart/related; got "
						+ relatedBranch.getContentType());
		Multipart related = (Multipart) relatedBranch.getContent();
		assertEquals(2, related.getCount(), "html part + ONE deduplicated logo part inside related");

		String htmlOne = related.getBodyPart(0).getContent().toString();
		String htmlTwo = root.getBodyPart(1).getContent().toString();
		assertEquals(cidValueOf(htmlOne), cidValueOf(htmlTwo),
				"the same file must yield the same CID value in the whole mail");

		BodyPart logoPart = related.getBodyPart(1);
		assertEquals(cidValueOf(htmlOne), unbracketed(logoPart.getHeader("Content-ID")[0]),
				"Issue #8: the single part's Content-ID must exactly match both references after <>-trim");
		assertEquals(1, countImageParts(root),
				"exactly one image part in the whole tree (dedupe across parts)");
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

	@Test
	@DisplayName("cid() on a missing file: empty string, no exception, no part, mail unchanged")
	void cidMissingFileReturnsEmptyString() throws Exception {
		writeTemplate("sig.html",
				"<#if cid('nope.png')?has_content><img src=\"cid:${cid('nope.png')}\"><#else>NO-LOGO</#if>");
		MilterHandlerProperties properties = properties();
		TemplateApplier applier = applier(properties, mail -> user());

		MimeMessage message = htmlMessage("<html><body>hi sig#sig#sig</body></html>");
		applier.applyTemplate(message);

		Multipart multipart = (Multipart) message.getContent();
		assertEquals(1, multipart.getCount(), "no inline part for a missing file");
		String html = multipart.getBodyPart(0).getContent().toString();
		assertTrue(html.contains("NO-LOGO"), "template must stay valid without the file; body: " + html);
		assertFalse(html.contains("cid:"), "no dead cid reference; body: " + html);
	}

	@Test
	@DisplayName("cid() path safety: traversal and absolute paths never read outside the template root")
	void cidRejectsUnsafePaths() throws Exception {
		writeLogoFile();
		// A file one level OUTSIDE the template root (the tempDir parent
		// itself) must not be readable through ../ traversal — and an
		// absolute path is rejected outright.
		Path secret = templateDir.getParent().resolve("cid-secret.png");
		Files.write(secret, new byte[] { (byte) 0x89, 'P', 'N', 'G', 0 });

		writeTemplate("sig.html",
				"A:${cid('../cid-secret.png')!''} B:${cid('/etc/passwd')!''}");
		MilterHandlerProperties properties = properties();
		TemplateApplier applier = applier(properties, mail -> user());

		MimeMessage message = htmlMessage("<html><body>hi sig#sig#sig</body></html>");
		applier.applyTemplate(message);

		Multipart multipart = (Multipart) message.getContent();
		assertEquals(1, multipart.getCount(), "no part must be attached for unsafe paths; got "
				+ multipart.getCount());
		String html = multipart.getBodyPart(0).getContent().toString();
		assertTrue(html.contains("A: B:"), "both unsafe calls must yield empty strings; body: " + html);
		Files.delete(secret);
	}

	@Test
	@DisplayName("plain text template: cid() works in the txt engine path too (empty for missing file)")
	void cidWorksInPlainTextPath() throws Exception {
		writeLogoFile();
		// The txt engine path: cid() is available; a txt template without
		// the img use case still embeds the part (usage: html templates
		// reference the file; a txt template may attach it for reference).
		writeTemplate("sig.txt", "N:${ldap.displayName} C:${cid('logo.png')}");
		MilterHandlerProperties properties = properties();
		TemplateApplier applier = applier(properties, mail -> user());

		MimeMessage message = new MimeMessage(jakarta.mail.Session.getInstance(new Properties()));
		MimeMultipart alternative = new MimeMultipart("alternative");
		BodyPart textPart = new jakarta.mail.internet.MimeBodyPart();
		textPart.setContent("hi sig#sig#sig", "text/plain; charset=UTF-8");
		alternative.addBodyPart(textPart);
		message.setContent(alternative);
		message.saveChanges();
		applier.applyTemplate(message);

		Multipart multipart = (Multipart) message.getContent();
		assertEquals(2, multipart.getCount(), "text part + logo part expected");
		String text = multipart.getBodyPart(0).getContent().toString();
		assertTrue(text.contains("N:Template Tester"), "txt template renders person data: " + text);
		assertTrue(text.contains("C:template-image."), "txt template carries the cid value: " + text);
	}

	@Test
	@DisplayName("unit: buildCidCore carries the @signature.jilter domain in the value (Issue #8)")
	void contentIdFormat() {
		TemplateCidMethod method = new TemplateCidMethod(
				new SignaturePhotoService(tikaBlobService()), templateDir.toString(),
				new TemplatePathResolver(templateDir.toString(), ""), () -> "example.com",
				new java.util.ArrayList<>());
		String core = method.buildCidCore("logo.png");
		assertTrue(core.startsWith("template-image.logo.png."), "core prefix; got " + core);
		assertTrue(core.endsWith("@" + CID_DOMAIN),
				"Issue #8: the domain is part of the CID value; got " + core);
		assertEquals(("@" + CID_DOMAIN).length(), core.length() - core.replace("@" + CID_DOMAIN, "").length(),
				"exactly one domain suffix expected (no double append); got " + core);
		assertTrue(core.length() > "template-image.logo.png.".length() + 10, "random base expected: " + core);
	}
}
