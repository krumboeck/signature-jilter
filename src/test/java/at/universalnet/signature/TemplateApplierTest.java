package at.universalnet.signature;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
import at.universalnet.ldap.api.main.entry.LdapMailAccount;
import at.universalnet.ldap.service.PersonAttributeResolverService;
import at.universalnet.signature.config.MilterHandlerProperties;
import at.universalnet.signature.config.TemplatePathResolver;
import at.universalnet.signature.service.BLOBServiceImpl;
import at.universalnet.signature.service.SignaturePhotoService;
import at.universalnet.signature.service.ToDataUrlMethod;
import freemarker.template.Configuration;

/**
 * Unit tests for the template name resolution order in TemplateApplier:
 * mark first, optional LDAP attribute override second (per person entry of
 * the mark's mail address), multidomain path resolution third, optional
 * default template fourth. The person entries are plain ODM POJOs (no LDAP
 * server needed); the resolver is a stub with fictitious data.
 */
class TemplateApplierTest {

	private static final String MARK = "sig#(?<template>[^#]*)(#(?<mailAddress>[^#]*))?#sig";

	@TempDir
	Path templateDir;

	// --- helpers -------------------------------------------------------------

	private Configuration freemarkerConfig() throws IOException {
		Configuration cfg = new Configuration(Configuration.VERSION_2_3_34);
		cfg.setDirectoryForTemplateLoading(templateDir.toFile());
		cfg.setDefaultEncoding("UTF-8");
		return cfg;
	}

	private MilterHandlerProperties properties(String ldapTemplateAttribute, String defaultName) {
		MilterHandlerProperties properties = new MilterHandlerProperties();
		properties.setMarkPattern(MARK);
		properties.setVarPattern("\\$\\{([^\\}]*)\\}");
		properties.setHtmlBodyStartPattern("<body[^>]*>\\s*");
		properties.setHtmlBodyEndPattern("\\s*</body>");
		properties.setDir(templateDir.toString());
		properties.setDomains("example.com");
		properties.setLdapTemplateAttribute(ldapTemplateAttribute);
		properties.setDefaultName(defaultName);
		return properties;
	}

	private TemplateApplier applier(MilterHandlerProperties properties,
		PersonAttributeResolverService resolver, String senderDomain) throws IOException {
		TemplateApplier applier = new TemplateApplier(properties, "none", resolver,
				freemarkerConfig(), new ToDataUrlMethod(),
				new TemplatePathResolver(templateDir.toString(), ""),
				new SignaturePhotoService(photoBlobService()));
		applier.bindMessage("sender@example.com", senderDomain);
		return applier;
	}

	/** BLOBService with the production Tika default detector. */
	private static at.universalnet.signature.service.BLOBService photoBlobService() {
		try {
			return new BLOBServiceImpl(new org.apache.tika.config.TikaConfig().getDetector());
		} catch (Exception e) {
			throw new IllegalStateException("Tika detector unavailable", e);
		}
	}

	private jakarta.mail.internet.MimeMessage textMessage(String body) throws jakarta.mail.MessagingException {
		jakarta.mail.Session session = jakarta.mail.Session.getInstance(new Properties());
		jakarta.mail.internet.MimeMessage message = new jakarta.mail.internet.MimeMessage(session);
		message.setContent(body, "text/plain; charset=UTF-8");
		message.saveChanges();
		return message;
	}

	private String apply(TemplateApplier applier, String body) throws Exception {
		jakarta.mail.internet.MimeMessage message = textMessage(body);
		applier.applyTemplate(message);
		return message.getContent().toString();
	}

	private void writeTemplate(String name, String content) throws IOException {
		Files.writeString(templateDir.resolve(name), content, StandardCharsets.UTF_8);
	}

	/** Fictitious AD user (ldap.object.type=ad) with a department value. */
	private static ActiveDirectoryUser adUser(String displayName, String department) {
		ActiveDirectoryUser user = new ActiveDirectoryUser();
		user.setDisplayName(displayName);
		user.setDepartment(department);
		return user;
	}

	/** Fictitious LDAP account (ldap.object.type=ldap) with a description value. */
	private static LdapMailAccount ldapAccount(String displayName, String description) {
		LdapMailAccount account = new LdapMailAccount();
		account.setDisplayName(displayName);
		account.setDescription(description);
		return account;
	}

	// --- level 1 + 2: mark vs. LDAP attribute --------------------------------

	@Test
	@DisplayName("ad entry: attribute set -> LDAP attribute overrides the mark template")
	void adAttributeOverridesMarkTemplate() throws Exception {
		writeTemplate("mark.txt", "MARK:${ldap.displayName}");
		writeTemplate("dept-template.txt", "DEPT:${ldap.displayName}");
		PersonAttributeResolverService resolver = mail -> adUser("Anna Admin", "dept-template");

		TemplateApplier applier = applier(properties("department", null), resolver, null);
		String result = apply(applier, "Hello\nsig#mark#sig\nbye");

		assertTrue(result.contains("DEPT:Anna Admin"), "LDAP attribute must override; body: " + result);
		assertTrue(!result.contains("MARK:"), "mark template must not be used; body: " + result);
	}

	@Test
	@DisplayName("ldap entry: attribute set -> LDAP attribute overrides the mark template")
	void ldapAccountAttributeOverridesMarkTemplate() throws Exception {
		writeTemplate("mark.txt", "MARK:${ldap.displayName}");
		writeTemplate("desc-template.txt", "DESC:${ldap.displayName}");
		PersonAttributeResolverService resolver = mail -> ldapAccount("Maxi Musterfrau", "desc-template");

		TemplateApplier applier = applier(properties("description", null), resolver, null);
		String result = apply(applier, "Hello\nsig#mark#sig\nbye");

		assertTrue(result.contains("DESC:Maxi Musterfrau"), "LDAP attribute must override; body: " + result);
	}

	@Test
	@DisplayName("attribute without value -> no override, mark template is used")
	void attributeWithoutValueKeepsMarkTemplate() throws Exception {
		writeTemplate("mark.txt", "MARK:${ldap.displayName}");
		PersonAttributeResolverService resolver = mail -> adUser("Anna Admin", null);

		TemplateApplier applier = applier(properties("department", null), resolver, null);
		String result = apply(applier, "Hello\nsig#mark#sig\nbye");

		assertTrue(result.contains("MARK:Anna Admin"), "mark template must be kept; body: " + result);
	}

	@Test
	@DisplayName("attribute not mapped on the entry class -> no override, no error")
	void unmappedAttributeKeepsMarkTemplate() throws Exception {
		writeTemplate("mark.txt", "MARK:${ldap.displayName}");
		PersonAttributeResolverService resolver = mail -> adUser("Anna Admin", "dept-template");

		// extensionAttribute1 is a valid LDAP attribute name but not mapped
		// on ActiveDirectoryUser — must count as "not set" (DEBUG log only).
		TemplateApplier applier = applier(properties("extensionAttribute1", null), resolver, null);
		String result = apply(applier, "Hello\nsig#mark#sig\nbye");

		assertTrue(result.contains("MARK:Anna Admin"), "mark template must be kept; body: " + result);
	}

	@Test
	@DisplayName("feature disabled (key unset) -> mark template is used despite attribute value")
	void disabledFeatureKeepsMarkTemplate() throws Exception {
		writeTemplate("mark.txt", "MARK:${ldap.displayName}");
		PersonAttributeResolverService resolver = mail -> adUser("Anna Admin", "dept-template");

		TemplateApplier applier = applier(properties(null, null), resolver, null);
		String result = apply(applier, "Hello\nsig#mark#sig\nbye");

		assertTrue(result.contains("MARK:Anna Admin"), "disabled feature must not override; body: " + result);
	}

	@Test
	@DisplayName("mark with alias address -> the person of the alias address decides the override")
	void aliasAddressPersonDecidesOverride() throws Exception {
		writeTemplate("mark.txt", "MARK:${mailAddress}");
		writeTemplate("alias-dept.txt", "ALIAS-DEPT:${mailAddress}");
		// The alias person carries the attribute, the From person does not.
		PersonAttributeResolverService resolver = mail -> "alias@example.com".equals(mail)
				? adUser("Alias Person", "alias-dept")
				: adUser("From Person", null);

		TemplateApplier applier = applier(properties("department", null), resolver, null);
		String result = apply(applier, "sig#mark#alias@example.com#sig");

		assertTrue(result.contains("ALIAS-DEPT:alias@example.com"),
				"the alias person's attribute must decide; body: " + result);
	}

	// --- level 4: default fallback --------------------------------------------

	@Test
	@DisplayName("mark template missing, default configured -> default template is used")
	void missingMarkTemplateWithDefaultUsesDefault() throws Exception {
		writeTemplate("fallback.txt", "DEFAULT:${ldap.displayName}");
		PersonAttributeResolverService resolver = mail -> adUser("Anna Admin", null);

		TemplateApplier applier = applier(properties(null, "fallback"), resolver, null);
		String result = apply(applier, "Hello\nsig#missing#sig\nbye");

		assertTrue(result.contains("DEFAULT:Anna Admin"), "default template must apply; body: " + result);
		assertTrue(!result.contains("sig#missing#sig"), "mark must be gone; body: " + result);
	}

	@Test
	@DisplayName("mark template missing, no default -> TemplateException (previous behaviour)")
	void missingMarkTemplateWithoutDefaultThrows() throws Exception {
		PersonAttributeResolverService resolver = mail -> adUser("Anna Admin", null);

		TemplateApplier applier = applier(properties(null, null), resolver, null);

		TemplateException exception = assertThrows(TemplateException.class,
				() -> apply(applier, "Hello\nsig#missing#sig\nbye"));
		assertTrue(exception.getMessage().contains("missing.txt"),
				"message must name the missing template: " + exception.getMessage());
	}

	@Test
	@DisplayName("default goes through the normal path resolution: domain directory first")
	void defaultResolvesThroughDomainDirectoryFirst() throws Exception {
		Path domainDir = templateDir.resolve("example.com");
		Files.createDirectories(domainDir);
		Files.writeString(domainDir.resolve("fallback.txt"), "DOMAIN-DEFAULT", StandardCharsets.UTF_8);
		writeTemplate("fallback.txt", "ROOT-DEFAULT");
		PersonAttributeResolverService resolver = mail -> adUser("Anna Admin", null);

		TemplateApplier applier = applier(properties(null, "fallback"), resolver, "example.com");
		String result = apply(applier, "Hello\nsig#missing#sig\nbye");

		assertTrue(result.contains("DOMAIN-DEFAULT"),
				"default must resolve domain directory first; body: " + result);
	}

	@Test
	@DisplayName("LDAP override points to a missing template -> default fallback applies")
	void ldapOverrideToMissingTemplateFallsBackToDefault() throws Exception {
		writeTemplate("mark.txt", "MARK");
		writeTemplate("fallback.txt", "DEFAULT");
		// Attribute value "not-installed" has no template anywhere.
		PersonAttributeResolverService resolver = mail -> adUser("Anna Admin", "not-installed");

		TemplateApplier applier = applier(properties("department", "fallback"), resolver, null);
		String result = apply(applier, "Hello\nsig#mark#sig\nbye");

		assertTrue(result.contains("DEFAULT"), "default must catch the missing override; body: " + result);
	}

	@Test
	@DisplayName("default equal to the failed name -> TemplateException (no pointless retry loop)")
	void defaultEqualToFailedNameStillThrows() throws Exception {
		PersonAttributeResolverService resolver = mail -> adUser("Anna Admin", null);

		TemplateApplier applier = applier(properties(null, "missing"), resolver, null);

		assertThrows(TemplateException.class, () -> apply(applier, "Hello\nsig#missing#sig\nbye"));
	}

	// --- level 1 baseline ------------------------------------------------------

	@Test
	@DisplayName("level 1 baseline: no override configured -> mark template renders with person data")
	void markTemplateRendersWithPersonData() throws Exception {
		writeTemplate("mark.txt", "M:${ldap.displayName}");
		PersonAttributeResolverService resolver = mail -> ldapAccount("Maxi Musterfrau", null);

		TemplateApplier applier = applier(properties(null, null), resolver, null);
		String result = apply(applier, "Hello\nsig#mark#sig\nbye");

		assertEquals("Hello\nM:Maxi Musterfrau\nbye", result, "flat replacement must stay unchanged");
	}
}
