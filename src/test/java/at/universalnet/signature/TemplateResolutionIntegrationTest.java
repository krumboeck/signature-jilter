package at.universalnet.signature;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringExtension;

import com.sendmail.jilter.JilterEOMActions;
import com.sendmail.jilter.JilterStatus;

/**
 * Integration test for the template name resolution with the full Spring
 * wiring (production component configuration against the embedded UnboundID
 * LDAP server, ldap.object.type=ldap): the LDAP attribute override and the
 * default template fallback run end-to-end through MilterHandler with
 * fictitious LDIF data. Uses its own template directory so the FreeMarker
 * negative-lookup cache of other tests cannot interfere.
 */
@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = Application.class)
@TestPropertySource(properties = {
        "template.dir=target/test-templates-resolution",
        "template.domains=example.com",
        "template.ldap.template.attribute=description",
        "template.default.name=sig-default",
        "ldap.object.type=ldap",
        "ldap.filter.objectclass=inetOrgPerson",
        "ldap.filter.mailAttributes=mail,mailAddresses"
})
class TemplateResolutionIntegrationTest {

	private static ApplicationIntegrationTest.EmbeddedServerSupport serverSupport;

	@Autowired
	private ApplicationContext applicationContext;

	private Path templateDir;

	@BeforeAll
	static void startEmbeddedLdap() throws Exception {
		Files.createDirectories(Path.of("target/test-templates-resolution"));
		serverSupport = ApplicationIntegrationTest.EmbeddedServerSupport.start();
	}

	@AfterAll
	static void stopEmbeddedLdap() {
		if (serverSupport != null) {
			serverSupport.close();
		}
	}

	@DynamicPropertySource
	static void ldapProperties(DynamicPropertyRegistry registry) {
		serverSupport.registerProperties(registry);
	}

	@BeforeEach
	void setUp() throws IOException {
		templateDir = Path.of("target/test-templates-resolution");
		Files.createDirectories(templateDir);
		// lsig@example.com carries description=sig-ldap-override in the LDIF.
		Files.writeString(templateDir.resolve("sig-ldap-override.txt"),
				"LDAP-OVERRIDE:${ldap.displayName}", StandardCharsets.UTF_8);
		Files.writeString(templateDir.resolve("sig-mark.txt"),
				"MARK:${ldap.displayName}", StandardCharsets.UTF_8);
		Files.writeString(templateDir.resolve("sig-default.txt"),
				"DEFAULT:${ldap.displayName}", StandardCharsets.UTF_8);
	}

	private void feed(MilterHandler handler, String from, String bodyText) {
		String[] fromArg = { from };
		assertEquals(JilterStatus.SMFIS_CONTINUE, handler.envfrom(fromArg, new Properties()));
		handler.header("Content-Type", "text/plain; charset=UTF-8");
		handler.body(java.nio.ByteBuffer.wrap(bodyText.getBytes(StandardCharsets.UTF_8)));
	}

	private String replacedBody(MilterHandler handler) {
		RecordingActions actions = new RecordingActions();
		assertEquals(JilterStatus.SMFIS_CONTINUE, handler.eom(actions, new Properties()));
		assertEquals(1, actions.replaceBodyCalls, "the mail must have been replaced");
		return new String(actions.lastBody, StandardCharsets.UTF_8);
	}

	@Test
	@DisplayName("integration: LDAP description attribute overrides the mark template end-to-end")
	void ldapAttributeOverridesMarkEndToEnd() throws IOException {
		MilterHandler handler = applicationContext.getBean(MilterHandler.class);
		feed(handler, "lsig@example.com", "Mail body\nsig#sig-mark#sig\nend");

		String body = replacedBody(handler);
		assertTrue(body.contains("LDAP-OVERRIDE:Lene Signatur"),
				"the description attribute must override the mark; body: " + body);
		assertTrue(!body.contains("sig#sig-mark#sig"), "mark must be gone: " + body);
	}

	@Test
	@DisplayName("integration: attribute value without template -> default fallback catches it end-to-end")
	void missingAttributeTemplateFallsBackToDefault() throws IOException {
		// usig@example.com carries description=sig-ldap-not-installed in the
		// LDIF; that template is deliberately never created -> the configured
		// default must catch it.
		MilterHandler handler = applicationContext.getBean(MilterHandler.class);
		feed(handler, "usig@example.com", "Mail body\nsig#sig-mark#sig\nend");

		String body = replacedBody(handler);
		assertTrue(body.contains("DEFAULT:Ute Signatur"),
				"default template must catch the missing override template; body: " + body);
	}

	/** Records replacebody calls for assertions. */
	private static final class RecordingActions implements JilterEOMActions {
		int replaceBodyCalls = 0;
		byte[] lastBody = null;

		@Override
		public void addheader(String headerf, String headerv) {
		}

		@Override
		public void chgheader(String headerf, int hdridx, String headerv) {
		}

		@Override
		public void addrcpt(String rcpt) {
		}

		@Override
		public void delrcpt(String rcpt) {
		}

		@Override
		public void replacebody(java.nio.ByteBuffer bodyp) {
			replaceBodyCalls++;
			byte[] data = new byte[bodyp.remaining()];
			bodyp.get(data);
			lastBody = data;
		}

		@Override
		public void progress() {
		}

		@Override
		public void finish(JilterStatus status) {
		}
	}
}
