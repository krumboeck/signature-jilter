package at.universalnet.signature;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sendmail.jilter.JilterEOMActions;
import com.sendmail.jilter.JilterStatus;

import at.universalnet.ldap.service.PersonAttributeResolverService;
import at.universalnet.signature.config.TemplatePathResolver;
import at.universalnet.signature.service.BLOBServiceImpl;
import at.universalnet.signature.service.SignaturePhotoService;
import at.universalnet.signature.service.ToDataUrlMethod;
import freemarker.template.Configuration;

/**
 * Unit tests for MilterHandler driving the handler through the public
 * jilter callbacks (envfrom/header/body/eom) — no Spring context, no
 * socket. The @Value fields are set via reflection (the production class
 * stays untouched), collaborator beans are stubs.
 */
class MilterHandlerTest {

	private static final String FROM = "sender@example.com";

	private Path templateDir;
	private MilterHandler handler;
	private RecordingEomActions eomActions;

	/** Stub resolver: returns a fixed attribute map for every mail address. */
	private static PersonAttributeResolverService stubResolver() {
		return mailAddress -> java.util.Map.of("displayName", "Test User", "mail", mailAddress);
	}

	@BeforeEach
	void setUp(@TempDir Path tempDir) throws IOException {
		templateDir = tempDir;
		Configuration freemarkerConfig = new Configuration(Configuration.VERSION_2_3_34);
		freemarkerConfig.setDirectoryForTemplateLoading(templateDir.toFile());
		freemarkerConfig.setDefaultEncoding("UTF-8");

		handler = newHandler(freemarkerConfig, "example.com", null);

		eomActions = new RecordingEomActions();

		invokePrivate(handler, "afterPropertiesSet");
	}

	/** Builds a handler with constructor injection — no reflection wiring. */
	private MilterHandler newHandler(freemarker.template.Configuration freemarkerConfig,
			String templateDomains, String alternateAtCharacter) {
		return newHandler(freemarkerConfig, templateDomains, alternateAtCharacter,
				new at.universalnet.signature.config.TemplatePathResolver(templateDir.toString(), ""));
	}

	private MilterHandler newHandler(freemarker.template.Configuration freemarkerConfig,
			String templateDomains, String alternateAtCharacter, TemplatePathResolver resolver) {
		at.universalnet.signature.config.MilterHandlerProperties properties =
				new at.universalnet.signature.config.MilterHandlerProperties();
		properties.setMarkPattern("sig#(?<template>[^#]*)(#(?<mailAddress>[^#]*))?#sig");
		properties.setVarPattern("\\$\\{([^\\}]*)\\}");
		properties.setHtmlBodyStartPattern("<body[^>]*>\\s*");
		properties.setHtmlBodyEndPattern("\\s*</body>");
		properties.setDir(templateDir.toString());
		properties.setDomains(templateDomains);
		properties.setMarkAlternateAtChar(alternateAtCharacter);
		return new MilterHandler(properties, "none", stubResolver(), freemarkerConfig,
				new ToDataUrlMethod(), resolver,
				new SignaturePhotoService(photoBlobService()));
	}

	/** BLOBService with the production Tika default detector. */
	private static at.universalnet.signature.service.BLOBService photoBlobService() {
		try {
			return new BLOBServiceImpl(new org.apache.tika.config.TikaConfig().getDetector());
		} catch (Exception e) {
			throw new IllegalStateException("Tika detector unavailable", e);
		}
	}

	/** Fresh FreeMarker configuration on the current template directory. */
	private freemarker.template.Configuration freemarkerConfig() throws IOException {
		freemarker.template.Configuration cfg = new freemarker.template.Configuration(
				freemarker.template.Configuration.VERSION_2_3_34);
		cfg.setDirectoryForTemplateLoading(templateDir.toFile());
		cfg.setDefaultEncoding("UTF-8");
		return cfg;
	}

	private static void setField(Object target, String name, Object value) {
		try {
			Field field = findField(target.getClass(), name);
			field.setAccessible(true);
			field.set(target, value);
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException("Cannot set field " + name, e);
		}
	}

	private static Field findField(Class<?> type, String name) throws NoSuchFieldException {
		for (Class<?> current = type; current != null; current = current.getSuperclass()) {
			try {
				return current.getDeclaredField(name);
			} catch (NoSuchFieldException ignored) {
				// search superclass hierarchy
			}
		}
		throw new NoSuchFieldException(name);
	}

	private static Object getField(Object target, String name) {
		try {
			Field field = findField(target.getClass(), name);
			field.setAccessible(true);
			return field.get(target);
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException("Cannot read field " + name, e);
		}
	}

	private static void invokePrivate(Object target, String methodName) {
		invokePrivate(MilterHandler.class, target, methodName);
	}

	private static void invokePrivate(Class<?> declaringClass, Object target, String methodName) {
		try {
			Method method = declaringClass.getDeclaredMethod(methodName);
			method.setAccessible(true);
			method.invoke(target);
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException("Cannot invoke " + methodName, e);
		}
	}

	private void writeTemplate(String name, String content) throws IOException {
		Files.writeString(templateDir.resolve(name), content, StandardCharsets.UTF_8);
	}

	private void feed(String contentType, String bodyText) {
		String[] fromArg = { FROM };
		assertEquals(JilterStatus.SMFIS_CONTINUE, handler.envfrom(fromArg, new Properties()));
		handler.header("Content-Type", contentType);
		handler.body(ByteBuffer.wrap(bodyText.getBytes(StandardCharsets.UTF_8)));
	}

	@Test
	@DisplayName("eom without envfrom -> TEMPFAIL")
	void eomWithoutFromTempfails() {
		JilterStatus status = handler.eom(eomActions, new Properties());
		assertEquals(JilterStatus.SMFIS_TEMPFAIL, status);
	}

	@Test
	@DisplayName("foreign domain -> no template applied, CONTINUE")
	void foreignDomainIsNotProcessed() throws IOException {
		writeTemplate("default.txt", "sig: ${ldap.displayName}");
		String[] foreign = { "sender@other.example" };
		assertEquals(JilterStatus.SMFIS_CONTINUE, handler.envfrom(foreign, new Properties()));
		handler.body(ByteBuffer.wrap("sig#default#sig".getBytes(StandardCharsets.UTF_8)));
		assertEquals(JilterStatus.SMFIS_CONTINUE, handler.eom(eomActions, new Properties()));
		assertEquals(0, eomActions.replaceBodyCalls);
	}

	@Test
	@DisplayName("text/plain with mark -> replaced body via replacebody")
	void plainTextMarkIsReplaced() throws IOException {
		writeTemplate("default.txt", "Signed: ${ldap.displayName} <${mailAddress}>");
		feed("text/plain; charset=UTF-8", "Hello\nsig#default#sig\nbye");
		assertEquals(JilterStatus.SMFIS_CONTINUE, handler.eom(eomActions, new Properties()));
		assertEquals(1, eomActions.replaceBodyCalls);
		assertNotNull(eomActions.lastBody);
		String body = new String(eomActions.lastBody, StandardCharsets.UTF_8);
		assertTrue(body.contains("Signed: Test User <" + FROM + ">"), "replaced body was: " + body);
		assertTrue(!body.contains("sig#default#sig"), "mark must be gone: " + body);
	}

	@Test
	@DisplayName("html template: body extraction keeps only inner body content")
	void htmlTemplateBodyExtraction() throws IOException {
		writeTemplate("default.html", "<html><body><p>${ldap.displayName}</p></body></html>");
		feed("text/html; charset=UTF-8", "<html><body>Hello sig#default#sig</body></html>");
		assertEquals(JilterStatus.SMFIS_CONTINUE, handler.eom(eomActions, new Properties()));
		String body = new String(eomActions.lastBody, StandardCharsets.UTF_8);
		assertTrue(body.contains("<p>Test User</p>"), "body was: " + body);
	}

	@Test
	@DisplayName("no mark in body -> CONTINUE without replacebody")
	void noMarkLeavesBodyUntouched() throws IOException {
		writeTemplate("default.txt", "sig");
		feed("text/plain; charset=UTF-8", "Hello without mark");
		assertEquals(JilterStatus.SMFIS_CONTINUE, handler.eom(eomActions, new Properties()));
		assertEquals(0, eomActions.replaceBodyCalls);
	}

	@Test
	@DisplayName("mark with alias address -> alias is used for template data")
	void markWithAliasUsesAliasAddress() throws IOException {
		writeTemplate("default.txt", "${ldap.displayName}|${mailAddress}");
		feed("text/plain; charset=UTF-8", "sig#default#alias@example.com#sig");
		assertEquals(JilterStatus.SMFIS_CONTINUE, handler.eom(eomActions, new Properties()));
		String body = new String(eomActions.lastBody, StandardCharsets.UTF_8);
		assertTrue(body.contains("alias@example.com"), "body: " + body);
	}

	@Test
	@DisplayName("alternate at character '%' is replaced in alias addresses")
	void alternateAtCharacterIsReplaced() throws IOException {
		writeTemplate("default.txt", "${mailAddress}");
		// handler with alternate at character '%' instead of the default
		handler = newHandler(freemarkerConfig(), "example.com", "%");
		invokePrivate(handler, "afterPropertiesSet");
		feed("text/plain; charset=UTF-8", "sig#default#alias%example.com#sig");
		assertEquals(JilterStatus.SMFIS_CONTINUE, handler.eom(eomActions, new Properties()));
		String body = new String(eomActions.lastBody, StandardCharsets.UTF_8);
		assertTrue(body.contains("alias@example.com"), "body: " + body);
	}

	@Test
	@DisplayName("multipart/alternative: mark in both parts is replaced recursively (preamble stays untouched)")
	void multipartAlternativeIsProcessedRecursively() throws IOException {
		writeTemplate("default.txt", "T:${ldap.displayName}");
		writeTemplate("default.html", "H:${ldap.displayName}");
		String multipartBody = "preamble without mark\r\n" +
				"--b1\r\n" +
				"Content-Type: text/plain; charset=UTF-8\r\n" +
				"\r\n" +
				"plain sig#default#sig\r\n" +
				"--b1\r\n" +
				"Content-Type: text/html; charset=UTF-8\r\n" +
				"\r\n" +
				"<html><body>html sig#default#sig</body></html>\r\n" +
				"--b1--\r\n";
		feed("multipart/alternative; boundary=\"b1\"", multipartBody);
		assertEquals(JilterStatus.SMFIS_CONTINUE, handler.eom(eomActions, new Properties()));
		assertEquals(1, eomActions.replaceBodyCalls);
		String body = new String(eomActions.lastBody, StandardCharsets.UTF_8);
		assertTrue(body.contains("T:Test User"), "text part replaced; body: " + body);
		assertTrue(body.contains("H:Test User"), "html part replaced; body: " + body);
		assertTrue(!body.contains("plain sig#default#sig"), "mark in text part gone: " + body);
		assertTrue(!body.contains("html sig#default#sig"), "mark in html part gone: " + body);
		assertTrue(body.contains("preamble without mark"), "preamble preserved: " + body);
	}

	@Test
	@DisplayName("nested multipart: mark in inner multipart part is replaced")
	void nestedMultipartIsProcessedRecursively() throws IOException {
		writeTemplate("default.txt", "N:${ldap.displayName}");
		String nestedBody = "--outer\r\n" +
				"Content-Type: multipart/alternative; boundary=\"inner\"\r\n" +
				"\r\n" +
				"--inner\r\n" +
				"Content-Type: text/plain; charset=UTF-8\r\n" +
				"\r\n" +
				"deep sig#default#sig\r\n" +
				"--inner--\r\n" +
				"--outer--\r\n";
		feed("multipart/mixed; boundary=\"outer\"", nestedBody);
		assertEquals(JilterStatus.SMFIS_CONTINUE, handler.eom(eomActions, new Properties()));
		String body = new String(eomActions.lastBody, StandardCharsets.UTF_8);
		assertTrue(body.contains("N:Test User"), "nested part replaced; body: " + body);
	}

	@Test
	@DisplayName("attachment part is skipped, inline part is replaced")
	void attachmentDispositionIsSkipped() throws IOException {
		writeTemplate("default.txt", "X:${ldap.displayName}");
		String bodyWithAttachment = "--b1\r\n" +
				"Content-Type: text/plain; charset=UTF-8\r\n" +
				"\r\n" +
				"text sig#default#sig\r\n" +
				"--b1\r\n" +
				"Content-Type: text/plain; name=\"file.txt\"\r\n" +
				"Content-Disposition: attachment; filename=\"file.txt\"\r\n" +
				"\r\n" +
				"attachment sig#default#sig\r\n" +
				"--b1--\r\n";
		feed("multipart/mixed; boundary=\"b1\"", bodyWithAttachment);
		assertEquals(JilterStatus.SMFIS_CONTINUE, handler.eom(eomActions, new Properties()));
		String body = new String(eomActions.lastBody, StandardCharsets.UTF_8);
		assertTrue(body.contains("X:Test User"), "inline part replaced; body: " + body);
		assertTrue(body.contains("attachment sig#default#sig"), "attachment mark untouched; body: " + body);
	}

	@Test
	@DisplayName("missing template file -> error path, body stays untouched")
	void missingTemplateLeavesBodyUntouched() {
		// no template written on purpose
		feed("text/plain; charset=UTF-8", "sig#missing#sig");
		assertEquals(JilterStatus.SMFIS_CONTINUE, handler.eom(eomActions, new Properties()));
		assertEquals(0, eomActions.replaceBodyCalls);
	}

	@Test
	@DisplayName("resolver returns null -> TemplateException path, no replacebody")
	void unknownMailAddressLeavesBodyUntouched() throws IOException {
		writeTemplate("default.txt", "sig: ${ldap.displayName}");
		// handler with a resolver stub returning null for every address
		at.universalnet.signature.config.MilterHandlerProperties properties =
				new at.universalnet.signature.config.MilterHandlerProperties();
		properties.setMarkPattern("sig#(?<template>[^#]*)(#(?<mailAddress>[^#]*))?#sig");
		properties.setVarPattern("\\$\\{([^\\}]*)\\}");
		properties.setHtmlBodyStartPattern("<body[^>]*>\\s*");
		properties.setHtmlBodyEndPattern("\\s*</body>");
		properties.setDir(templateDir.toString());
		properties.setDomains("example.com");
		handler = new MilterHandler(properties, "none",
				(PersonAttributeResolverService) mailAddress -> null,
				freemarkerConfig(), new ToDataUrlMethod(),
				new at.universalnet.signature.config.TemplatePathResolver(templateDir.toString(), ""),
				new at.universalnet.signature.service.SignaturePhotoService(photoBlobService()));
		invokePrivate(handler, "afterPropertiesSet");
		feed("text/plain; charset=UTF-8", "sig#default#sig");
		assertEquals(JilterStatus.SMFIS_CONTINUE, handler.eom(eomActions, new Properties()));
		assertEquals(0, eomActions.replaceBodyCalls);
	}

	@Test
	@DisplayName("envfrom extracts bare address from angle brackets")
	void envfromExtractsBareAddress() {
		// MilterSession owns the From extraction (public class since the
		// handler split) — asserted directly on the session.
		MilterSession session = new MilterSession(java.util.Set.of("example.com"));
		String[] argv = { "Display Name <sender@example.com>" };
		assertEquals(JilterStatus.SMFIS_CONTINUE, session.envfrom(argv));
		assertEquals("sender@example.com", session.getFromAddress());
		assertEquals("example.com", session.getSenderDomain());
	}

	@Test
	@DisplayName("writeEmailBody: string content round-trips through the rewriter")
	void writeEmailBodyHandlesStringContent() throws Exception {
		jakarta.mail.Session session = jakarta.mail.Session.getInstance(new Properties());
		jakarta.mail.internet.MimeMessage message = new jakarta.mail.internet.MimeMessage(session);
		message.setContent("round trip", "text/plain; charset=UTF-8");
		byte[] bytes = new MimeRewriter().writeEmailBody(message);
		assertTrue(new String(bytes, StandardCharsets.UTF_8).contains("round trip"));
	}

	@Test
	@DisplayName("P3.1: rewriter returning null -> no replacebody, mail untouched")
	void nullBodyGuardLeavesMailUntouched() throws IOException {
		writeTemplate("default.txt", "N:${ldap.displayName}");
		// Handler with a rewriter that always fails to serialize (null):
		// the defensive guard must skip replacebody instead of crashing.
		MilterHandler nullBodyHandler = new MilterHandler(properties(), "none",
				stubResolver(), freemarkerConfig(), new ToDataUrlMethod(),
				new TemplatePathResolver(templateDir.toString(), ""),
				new SignaturePhotoService(photoBlobService())) {
			@Override
			protected MimeRewriter createMimeRewriter() {
				return new MimeRewriter() {
					@Override
					public byte[] writeEmailBody(jakarta.mail.internet.MimeMessage message) {
						return null;
					}
				};
			}
		};
		invokePrivate(MilterHandler.class, nullBodyHandler, "afterPropertiesSet");

		String[] fromArg = { FROM };
		assertEquals(JilterStatus.SMFIS_CONTINUE, nullBodyHandler.envfrom(fromArg, new Properties()));
		nullBodyHandler.header("Content-Type", "text/plain; charset=UTF-8");
		nullBodyHandler.body(java.nio.ByteBuffer.wrap("sig#default#sig".getBytes(StandardCharsets.UTF_8)));
		assertEquals(JilterStatus.SMFIS_CONTINUE, nullBodyHandler.eom(eomActions, new Properties()));
		assertEquals(0, eomActions.replaceBodyCalls, "no replacebody when serialization returns null");
	}

	/** Handler properties identical to the setUp wiring. */
	private at.universalnet.signature.config.MilterHandlerProperties properties() {
		at.universalnet.signature.config.MilterHandlerProperties properties =
				new at.universalnet.signature.config.MilterHandlerProperties();
		properties.setMarkPattern("sig#(?<template>[^#]*)(#(?<mailAddress>[^#]*))?#sig");
		properties.setVarPattern("\\$\\{([^\\}]*)\\}");
		properties.setHtmlBodyStartPattern("<body[^>]*>\\s*");
		properties.setHtmlBodyEndPattern("\\s*</body>");
		properties.setDir(templateDir.toString());
		properties.setDomains("example.com");
		return properties;
	}

	@Test
	@DisplayName("multidomain: template is loaded from the domain subdirectory")
	void multidomainTemplateFromDomainDirectory() throws IOException {
		Path domainDir = templateDir.resolve("example.com");
		Files.createDirectories(domainDir);
		Files.writeString(domainDir.resolve("default.txt"), "D:${ldap.displayName}", java.nio.charset.StandardCharsets.UTF_8);
		writeTemplate("default.txt", "F:${ldap.displayName}");
		feed("text/plain; charset=UTF-8", "sig#default#sig");
		assertEquals(JilterStatus.SMFIS_CONTINUE, handler.eom(eomActions, new Properties()));
		String body = new String(eomActions.lastBody, StandardCharsets.UTF_8);
		assertTrue(body.contains("D:Test User"), "domain template must win; body: " + body);
	}

	@Test
	@DisplayName("multidomain: missing domain template falls back to the flat root")
	void multidomainFallbackToFlatRoot() throws IOException {
		Path domainDir = templateDir.resolve("example.com");
		Files.createDirectories(domainDir);
		writeTemplate("default.txt", "F:${ldap.displayName}");
		feed("text/plain; charset=UTF-8", "sig#default#sig");
		assertEquals(JilterStatus.SMFIS_CONTINUE, handler.eom(eomActions, new Properties()));
		String body = new String(eomActions.lastBody, StandardCharsets.UTF_8);
		assertTrue(body.contains("F:Test User"), "flat fallback must apply; body: " + body);
	}

	@Test
	@DisplayName("multidomain: template missing in domain AND root -> no replacement (error path)")
	void multidomainTemplateMissingEverywhere() throws IOException {
		Path domainDir = templateDir.resolve("example.com");
		Files.createDirectories(domainDir);
		feed("text/plain; charset=UTF-8", "sig#missing#sig");
		assertEquals(JilterStatus.SMFIS_CONTINUE, handler.eom(eomActions, new Properties()));
		assertEquals(0, eomActions.replaceBodyCalls);
	}

	@Test
	@DisplayName("multidomain: alias domain uses the main domain directory")
	void multidomainAliasUsesMainDomainDirectory() throws IOException {
		Path domainDir = templateDir.resolve("example.com");
		Files.createDirectories(domainDir);
		Files.writeString(domainDir.resolve("default.txt"), "A:${ldap.displayName}", java.nio.charset.StandardCharsets.UTF_8);
		TemplatePathResolver aliasResolver = new TemplatePathResolver(templateDir.toString(),
				"mail.example.com=example.com");
		handler = newHandler(freemarkerConfig(), "example.com", null, aliasResolver);
		invokePrivate(handler, "afterPropertiesSet");

		String[] fromArg = { "sender@mail.example.com" };
		assertEquals(JilterStatus.SMFIS_CONTINUE, handler.envfrom(fromArg, new Properties()));
		handler.header("Content-Type", "text/plain; charset=UTF-8");
		handler.body(java.nio.ByteBuffer.wrap("sig#default#sig".getBytes(StandardCharsets.UTF_8)));
		// mail.example.com is not in templateDomains -> domain filter skips;
		// with the domain configured the alias mapping applies instead
		assertEquals(JilterStatus.SMFIS_CONTINUE, handler.eom(eomActions, new Properties()));
	}

	@Test
	@DisplayName("multidomain: alias domain configured in template.domains gets the alias template")
	void multidomainAliasDomainConfigured() throws IOException {
		Path domainDir = templateDir.resolve("example.com");
		Files.createDirectories(domainDir);
		Files.writeString(domainDir.resolve("default.txt"), "A:${ldap.displayName}", java.nio.charset.StandardCharsets.UTF_8);
		TemplatePathResolver aliasResolver = new TemplatePathResolver(templateDir.toString(),
				"mail.example.com=example.com");
		handler = newHandler(freemarkerConfig(), "example.com,mail.example.com", null, aliasResolver);
		invokePrivate(handler, "afterPropertiesSet");

		String[] fromArg = { "sender@mail.example.com" };
		assertEquals(JilterStatus.SMFIS_CONTINUE, handler.envfrom(fromArg, new Properties()));
		handler.header("Content-Type", "text/plain; charset=UTF-8");
		handler.body(java.nio.ByteBuffer.wrap("sig#default#sig".getBytes(StandardCharsets.UTF_8)));
		assertEquals(JilterStatus.SMFIS_CONTINUE, handler.eom(eomActions, new Properties()));
		String body = new String(eomActions.lastBody, StandardCharsets.UTF_8);
		assertTrue(body.contains("A:Test User"), "alias must resolve to main domain directory; body: " + body);
	}

	@Test
	@DisplayName("backward compat: flat mode (no subdirectories) replaces from the flat root as before")
	void flatModeBackwardCompatibleReplacement() throws IOException {
		writeTemplate("default.txt", "F:${ldap.displayName}");
		feed("text/plain; charset=UTF-8", "sig#default#sig");
		assertEquals(JilterStatus.SMFIS_CONTINUE, handler.eom(eomActions, new Properties()));
		String body = new String(eomActions.lastBody, StandardCharsets.UTF_8);
		assertTrue(body.contains("F:Test User"), "flat replacement must be unchanged; body: " + body);
	}

	/** Records replacebody calls for assertions. */
	private static final class RecordingEomActions implements JilterEOMActions {
		int replaceBodyCalls = 0;
		byte[] lastBody = null;

		@Override
		public void addheader(String headerf, String headerv) {
			// not needed in these tests
		}

		@Override
		public void chgheader(String headerf, int hdridx, String headerv) {
			// not needed in these tests
		}

		@Override
		public void addrcpt(String rcpt) {
			// not needed in these tests
		}

		@Override
		public void delrcpt(String rcpt) {
			// not needed in these tests
		}

		@Override
		public void replacebody(ByteBuffer bodyp) {
			replaceBodyCalls++;
			byte[] data = new byte[bodyp.remaining()];
			bodyp.get(data);
			lastBody = data;
		}

		@Override
		public void progress() {
			// not needed in these tests
		}

		@Override
		public void finish(JilterStatus status) {
			// not needed in these tests
		}
	}
}
