package at.universalnet.signature;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
import at.universalnet.signature.config.MilterHandlerProperties;
import at.universalnet.signature.config.TemplatePathResolver;
import at.universalnet.signature.service.BLOBService;
import at.universalnet.signature.service.BLOBServiceImpl;
import at.universalnet.signature.service.SignaturePhotoService;
import at.universalnet.signature.service.ToDataUrlMethod;
import freemarker.template.Configuration;
import jakarta.mail.BodyPart;
import jakarta.mail.Multipart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;

/**
 * Tests for the short mark (Issue #9, 1.4.0): the optional second mark
 * (template.mark.default-pattern, e.g. #signature#) derives its template
 * from the sender domain via the chain pattern group >
 * template.mark.default-template-overrides.&lt;domain&gt; >
 * template.mark.default-template. The classic mark path stays untouched
 * (backward compatibility is the core regression here), both marks can
 * coexist in one body, and the render pipeline is the shared one —
 * including the Issue #8 CID invariant for cid() templates over the
 * short mark.
 */
class ShortMarkTest {

	private static final String MARK = "sig#(?<template>[^#]*)(#(?<mailAddress>[^#]*))?#sig";

	private static final String SHORT_MARK = "#signature#";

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

	private TemplateApplier applier(MilterHandlerProperties properties, String fromAddress, String senderDomain,
			String domainAliases) throws IOException {
		TemplateApplier applier = new TemplateApplier(properties, "none", mail -> user(),
				freemarkerConfig(), new ToDataUrlMethod(),
				new TemplatePathResolver(templateDir.toString(), domainAliases),
				new SignaturePhotoService(tikaBlobService()));
		applier.bindMessage(fromAddress, senderDomain);
		return applier;
	}

	private TemplateApplier applier(MilterHandlerProperties properties) throws IOException {
		return applier(properties, "sender@example.com", "example.com", "");
	}

	/** Fictitious AD user with a department value for the LDAP attribute tests. */
	private static ActiveDirectoryUser adUserWithDepartment(String displayName, String department) {
		ActiveDirectoryUser user = new ActiveDirectoryUser();
		user.setDisplayName(displayName);
		user.setDepartment(department);
		return user;
	}

	// --- LDAP template attribute override also applies to the short mark ------

	@Test
	@DisplayName("short mark: configured LDAP template attribute beats the domain override and global default")
	void shortMarkLdapAttributeOverridesChain() throws Exception {
		writeTemplate("corporate.html", "CORP-${ldap.displayName}");
		writeTemplate("dept-template.html", "DEPT-${ldap.displayName}");
		MilterHandlerProperties properties = properties();
		properties.setMarkDefaultPattern(SHORT_MARK);
		properties.setMarkDefaultTemplate("plain-default");
		properties.getMarkDefaultTemplateOverrides().put("example.com", "corporate");
		properties.setLdapTemplateAttribute("department");

		TemplateApplier applier = new TemplateApplier(properties, "none", mail -> adUserWithDepartment("Lda Pain", "dept-template"),
				freemarkerConfig(), new ToDataUrlMethod(),
				new TemplatePathResolver(templateDir.toString(), ""),
				new SignaturePhotoService(tikaBlobService()));
		applier.bindMessage("sender@example.com", "example.com");
		MimeMessage message = htmlMessage("<html><body>Hi #signature#</body></html>");
		applier.applyTemplate(message);

		String html = ((Multipart) message.getContent()).getBodyPart(0).getContent().toString();
		assertTrue(html.contains("DEPT-Lda Pain"),
				"the LDAP attribute template must render (beats domain override AND global default); body: " + html);
		assertFalse(html.contains(SHORT_MARK), "raw short mark must be gone; body: " + html);
	}

	@Test
	@DisplayName("short mark: person without the attribute value keeps the chain result (domain override)")
	void shortMarkLdapAttributeMissingKeepsChainResult() throws Exception {
		writeTemplate("corporate.html", "CORP-${ldap.displayName}");
		MilterHandlerProperties properties = properties();
		properties.setMarkDefaultPattern(SHORT_MARK);
		properties.getMarkDefaultTemplateOverrides().put("example.com", "corporate");
		properties.setLdapTemplateAttribute("department");

		// Same attribute name, but the person entry carries no value
		TemplateApplier applier = new TemplateApplier(properties, "none", mail -> user(),
				freemarkerConfig(), new ToDataUrlMethod(),
				new TemplatePathResolver(templateDir.toString(), ""),
				new SignaturePhotoService(tikaBlobService()));
		applier.bindMessage("sender@example.com", "example.com");
		MimeMessage message = htmlMessage("<html><body>Hi #signature#</body></html>");
		applier.applyTemplate(message);

		String html = ((Multipart) message.getContent()).getBodyPart(0).getContent().toString();
		assertTrue(html.contains("CORP-Template Tester"),
				"without an attribute value the chain result (domain override) must keep winning; body: " + html);
	}

	private static ActiveDirectoryUser user() {
		ActiveDirectoryUser user = new ActiveDirectoryUser();
		user.setDisplayName("Template Tester");
		return user;
	}

	private void writeTemplate(String name, String content) throws IOException {
		Files.writeString(templateDir.resolve(name), content, StandardCharsets.UTF_8);
	}

	/** Copies the real test PNG from the classpath into the template directory. */
	private void writeLogoFile() throws IOException {
		try (InputStream in = getClass().getResourceAsStream("/template-cid/logo.png")) {
			assertNotNull(in, "test resource /template-cid/logo.png must exist");
			Files.copy(in, templateDir.resolve("logo.png"));
		}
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
	 * source of truth of the template reference (Issue #8: including the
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

	/** Content-ID header value after {@code <>}-trim (Horde/NC semantics, Issue #8). */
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

	// --- default off: backward compatibility regression -----------------------

	@Test
	@DisplayName("default-pattern unset (default config): literal #signature# stays untouched next to a classic mark")
	void shortMarkUnconfiguredLiteralStaysUntouched() throws Exception {
		writeTemplate("sig.html", "CLASSIC-${ldap.displayName}");
		TemplateApplier applier = applier(properties());

		// Two text parts: the classic mark in the first, the literal in
		// the second. (In ONE part the classic pattern's greedy optional
		// alias segment would span into a later "#sig…" literal —
		// pre-existing classic behaviour, see the README note.)
		MimeMessage message = new MimeMessage(jakarta.mail.Session.getInstance(new Properties()));
		MimeMultipart alternative = new MimeMultipart("alternative");
		BodyPart classicPart = new jakarta.mail.internet.MimeBodyPart();
		classicPart.setContent("<html><body>sig#sig#sig</body></html>", "text/html; charset=UTF-8");
		BodyPart literalPart = new jakarta.mail.internet.MimeBodyPart();
		literalPart.setContent("<html><body>features #signature# provide</body></html>", "text/html; charset=UTF-8");
		alternative.addBodyPart(classicPart);
		alternative.addBodyPart(literalPart);
		message.setContent(alternative);
		message.saveChanges();

		applier.applyTemplate(message);

		Multipart multipart = (Multipart) message.getContent();
		String classicHtml = multipart.getBodyPart(0).getContent().toString();
		String literalHtml = multipart.getBodyPart(1).getContent().toString();
		assertTrue(classicHtml.contains("CLASSIC-Template Tester"), "classic mark must render; body: " + classicHtml);
		assertEquals("<html><body>features #signature# provide</body></html>", literalHtml,
				"unsolicited literal must stay UNTOUCHED byte-identically (feature off); body: " + literalHtml);
	}

	@Test
	@DisplayName("default-pattern unset, no classic mark: mail passes through unchanged (MarkNotFoundException)")
	void shortMarkUnconfiguredWithoutClassicMarkPassesThrough() throws Exception {
		TemplateApplier applier = applier(properties());

		MimeMessage message = htmlMessage("<html><body>nothing but #signature# here</body></html>");
		assertThrows(MarkNotFoundException.class, () -> applier.applyTemplate(message),
				"mail without any configured mark must pass unchanged (nothing may be eaten)");
	}

	// --- short mark replaces with the resolved template -----------------------

	@Test
	@DisplayName("short mark configured: default-template renders, raw mark vanished, no extra parts")
	void shortMarkReplacesWithGlobalDefaultTemplate() throws Exception {
		writeTemplate("acme.html", "<p>${ldap.displayName}</p>");
		MilterHandlerProperties properties = properties();
		properties.setMarkDefaultPattern(SHORT_MARK);
		properties.setMarkDefaultTemplate("acme");
		TemplateApplier applier = applier(properties);

		MimeMessage message = htmlMessage("<html><body>Hi #signature#End</body></html>");
		applier.applyTemplate(message);

		Multipart multipart = (Multipart) message.getContent();
		assertEquals(1, multipart.getCount(), "no inline part expected");
		String html = multipart.getBodyPart(0).getContent().toString();
		assertTrue(html.contains("Template Tester"), "global default template must render; body: " + html);
		assertFalse(html.contains(SHORT_MARK), "raw short mark must be GONE; body: " + html);
		assertTrue(html.contains("Hi <p>Template Tester</p>End"), "mark must be spliced in place; body: " + html);
	}

	@Test
	@DisplayName("domain override beats the global default (other senders keep the global)")
	void shortMarkDomainOverrideBeatsGlobalDefault() throws Exception {
		writeTemplate("corporate.html", "CORP-${ldap.displayName}");
		writeTemplate("plain.html", "PLAIN-${ldap.displayName}");
		MilterHandlerProperties properties = properties();
		properties.setMarkDefaultPattern(SHORT_MARK);
		properties.setMarkDefaultTemplate("plain");
		properties.getMarkDefaultTemplateOverrides().put("example.com", "corporate");

		// Sender of the override domain -> override template
		TemplateApplier overrideApplier = applier(properties, "sender@example.com", "example.com", "");
		MimeMessage overrideMessage = htmlMessage("<html><body>Hi #signature#</body></html>");
		overrideApplier.applyTemplate(overrideMessage);
		String overHtml = ((Multipart) overrideMessage.getContent()).getBodyPart(0).getContent().toString();
		assertTrue(overHtml.contains("CORP-Template Tester"),
				"domain override template must render; body: " + overHtml);

		// Sender of a domain WITHOUT override -> global fallback
		TemplateApplier globalApplier = applier(properties, "sender@other.example", "other.example", "");
		MimeMessage globalMessage = htmlMessage("<html><body>Hi #signature#</body></html>");
		globalApplier.applyTemplate(globalMessage);
		String globHtml = ((Multipart) globalMessage.getContent()).getBodyPart(0).getContent().toString();
		assertTrue(globHtml.contains("PLAIN-"), "sender without override keeps the global default; body: " + globHtml);
	}

	@Test
	@DisplayName("resolution chain: pattern template group > domain override; empty group falls through to the override")
	void shortMarkTemplateGroupBeatsOverrideAndEmptyGroupFallsThrough() throws Exception {
		writeTemplate("fromgroup.html", "GRP-${ldap.displayName}");
		writeTemplate("corporate.html", "CORP-${ldap.displayName}");
		MilterHandlerProperties properties = properties();
		// Pattern with an OPTIONAL template group: values may be empty
		properties.setMarkDefaultPattern("#sig(?<template>[a-z0-9]*)#");
		properties.setMarkDefaultTemplate("plain");
		properties.getMarkDefaultTemplateOverrides().put("example.com", "corporate");

		TemplateApplier applier = applier(properties);

		MimeMessage groupMessage = htmlMessage("<html><body>A #sigfromgroup# B</body></html>");
		applier.applyTemplate(groupMessage);
		String groupHtml = ((Multipart) groupMessage.getContent()).getBodyPart(0).getContent().toString();
		assertTrue(groupHtml.contains("GRP-Template Tester"),
				"the pattern's template group must win over domain override and global; body: " + groupHtml);

		// Empty group: chain level 2 (domain override) takes over
		TemplateApplier fallbackApplier = applier(properties);
		MimeMessage emptyMessage = htmlMessage("<html><body>A #sig# B</body></html>");
		fallbackApplier.applyTemplate(emptyMessage);
		String emptyHtml = ((Multipart) emptyMessage.getContent()).getBodyPart(0).getContent().toString();
		assertTrue(emptyHtml.contains("CORP-Template Tester"),
				"an empty group must fall through to the domain override; body: " + emptyHtml);
	}

	@Test
	@DisplayName("alias sender maps to the main domain's override (template.domain.aliases reuse)")
	void shortMarkAliasSenderMapsToMainDomainOverride() throws Exception {
		writeTemplate("corporate.html", "CORP-${ldap.displayName}");
		MilterHandlerProperties properties = properties();
		properties.setMarkDefaultPattern(SHORT_MARK);
		properties.getMarkDefaultTemplateOverrides().put("example.com", "corporate");

		TemplateApplier applier = applier(properties, "user@mail.example.com", "mail.example.com",
				"mail.example.com=example.com");
		MimeMessage message = htmlMessage("<html><body>Hi #signature#</body></html>");
		applier.applyTemplate(message);

		String html = ((Multipart) message.getContent()).getBodyPart(0).getContent().toString();
		assertTrue(html.contains("CORP-Template Tester"),
				"alias sender must resolve to the main domain's override (same alias list as multidomain); body: " + html);
	}

	@Test
	@DisplayName("pattern set, no template configured anywhere: WARN, raw mark stays, mail passes (MarkNotFoundException)")
	void shortMarkWithoutTemplateWarnsAndLeavesRawMark() throws Exception {
		MilterHandlerProperties properties = properties();
		properties.setMarkDefaultPattern(SHORT_MARK);
		TemplateApplier applier = applier(properties);

		MimeMessage message = htmlMessage("<html><body>Hi #signature#</body></html>");
		assertThrows(MarkNotFoundException.class, () -> applier.applyTemplate(message),
				"chain level 4 (nothing configured) must leave the raw mark and pass the mail unchanged");
	}

	// --- both marks in one body ------------------------------------------------

	@Test
	@DisplayName("classic and short mark in one body: both replaced, classic pass first")
	void bothMarksInOneBodyAreReplaced() throws Exception {
		writeTemplate("sig.html", "CLASSIC-${ldap.displayName}");
		writeTemplate("shortsig.html", "SHORT-${ldap.displayName}");
		MilterHandlerProperties properties = properties();
		properties.setMarkDefaultPattern(SHORT_MARK);
		properties.setMarkDefaultTemplate("shortsig");
		TemplateApplier applier = applier(properties);

		// The short mark sits BEFORE the classic mark: the classic
		// pattern's greedy optional alias segment would span a LATER
		// "#sig…" literal in the same part (pre-existing classic
		// behaviour, unrelated to the short mark feature).
		MimeMessage message = htmlMessage("<html><body>Hi #signature# mid sig#sig#sig bye</body></html>");
		applier.applyTemplate(message);

		Multipart multipart = (Multipart) message.getContent();
		assertEquals(1, multipart.getCount(), "no inline part expected");
		String html = multipart.getBodyPart(0).getContent().toString();
		assertTrue(html.contains("CLASSIC-Template Tester"), "classic mark must render; body: " + html);
		assertTrue(html.contains("SHORT-Template Tester"), "short mark must render too; body: " + html);
		assertFalse(html.contains("sig#"), "classic raw mark must be gone; body: " + html);
		assertFalse(html.contains(SHORT_MARK), "short raw mark must be gone; body: " + html);
		assertTrue(html.contains(" mid ") && html.endsWith("bye</body></html>"),
				"marks must be spliced in place; body: " + html);
	}

	// --- shared render pipeline: cid() over the short mark, Issue #8 invariant --

	@Test
	@DisplayName("short mark + cid(): html cid reference === part Content-ID after <>-trim (Issue #8 invariant holds)")
	void shortMarkWithCidKeepsIssue8Invariant() throws Exception {
		writeLogoFile();
		writeTemplate("logo.html", "<p>${ldap.displayName}</p><img src=\"cid:${cid('logo.png')}\">");
		MilterHandlerProperties properties = properties();
		properties.setMarkDefaultPattern(SHORT_MARK);
		properties.setMarkDefaultTemplate("logo");
		TemplateApplier applier = applier(properties);

		MimeMessage message = htmlMessage("<html><body>Hi #signature#</body></html>");
		applier.applyTemplate(message);

		// Since 1.4.1: html + logo part pair up inside multipart/related.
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
		assertTrue(html.contains("Template Tester"), "short mark template must render; body: " + html);
		assertFalse(html.contains(SHORT_MARK), "raw short mark must be gone; body: " + html);

		BodyPart logoPart = multipart.getBodyPart(1);
		assertTrue(logoPart.getContentType().startsWith("image/png"),
				"logo part type expected image/png, got " + logoPart.getContentType());
		String[] contentIdHeaders = logoPart.getHeader("Content-ID");
		assertNotNull(contentIdHeaders, "logo part needs a Content-ID header");
		assertEquals(1, contentIdHeaders.length);
		// Issue #8: DIRECT comparison — rendered cid: reference against the
		// part's Content-ID after <>-trim (Horde/NC strict equality), with
		// NO reconstruction by appending the domain.
		String htmlCidValue = cidValueOf(html);
		assertTrue(htmlCidValue.endsWith("@signature.jilter"),
				"the reference must carry the full Content-ID incl. domain; got " + htmlCidValue);
		assertEquals(htmlCidValue, unbracketed(contentIdHeaders[0]),
				"Issue #8 invariant over the short mark: html cid: reference must equal the part Content-ID after "
						+ "<>-trim; ref: " + htmlCidValue);
		assertEquals("inline", logoPart.getDisposition(), "logo part must be Content-Disposition: inline");
	}
}
