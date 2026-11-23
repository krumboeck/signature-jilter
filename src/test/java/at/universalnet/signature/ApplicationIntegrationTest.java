package at.universalnet.signature;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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

import com.sendmail.jilter.JilterStatus;

import at.universalnet.ldap.service.PersonAttributeResolverService;

/**
 * Integration test: full Spring context with the production component wiring
 * (LdapConfig, repositories, mapper, resolver, FreemarkerConfig, templates)
 * against the embedded UnboundID LDAP server. The MilterHandler bean is
 * driven through the jilter callbacks like in production.
 */
@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = Application.class)
@TestPropertySource(properties = {
        "template.dir=target/test-templates",
        "template.domains=example.com",
        "ldap.object.type=ldap",
        "ldap.filter.objectclass=inetOrgPerson",
        "ldap.filter.mailAttributes=mail,mailAddresses"
})
class ApplicationIntegrationTest {

	private static EmbeddedServerSupport serverSupport;

	@Autowired
	private ApplicationContext applicationContext;

	@Autowired
	private PersonAttributeResolverService personAttributeResolverService;

	private Path templateDir;

	@BeforeAll
	static void startEmbeddedLdap() throws Exception {
		// The template directory must exist before the Spring context boots
		// (FreemarkerConfig fails hard on a missing template dir).
		Files.createDirectories(Path.of("target/test-templates"));
		serverSupport = EmbeddedServerSupport.start();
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
		templateDir = Path.of("target/test-templates");
		Files.createDirectories(templateDir);
		Files.writeString(templateDir.resolve("sig-test.txt"), "Hallo ${ldap.displayName}!", StandardCharsets.UTF_8);
	}

	@Test
	@DisplayName("multidomain integration: domain subdirectory template wins over flat root")
	void multidomainDomainDirectoryIntegration() throws IOException {
		// Domain mode: example.com subdirectory with its own template.
		// Uses a dedicated template name (sig-domain): the fallback test caches
		// a negative lookup for example.com/sig-test.txt in the FreeMarker
		// template cache (5s update delay), which would shadow this test.
		Path domainDir = templateDir.resolve("example.com");
		Files.createDirectories(domainDir);
		Files.writeString(domainDir.resolve("sig-domain.txt"), "Domain: ${ldap.displayName}", StandardCharsets.UTF_8);
		try {
			MilterHandler handler = newHandler();
			feed(handler, "text/plain; charset=UTF-8", "Mail body\nsig#sig-domain#sig\nend");
			RecordingActions actions = new RecordingActions();
			assertEquals(JilterStatus.SMFIS_CONTINUE, handler.eom(actions, new Properties()));
			assertEquals(1, actions.replaceBodyCalls);
			String body = new String(actions.lastBody, StandardCharsets.UTF_8);
			assertTrue(body.contains("Domain: Maxi Musterfrau"), "domain template must win; body: " + body);
		} finally {
			// remove the domain directory again so other tests stay in flat mode
			try (var walk = Files.walk(domainDir)) {
				walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
			}
		}
	}

	@Test
	@DisplayName("multidomain integration: fallback to flat root when domain template is missing")
	void multidomainFallbackIntegration() throws IOException {
		Path domainDir = templateDir.resolve("example.com");
		Files.createDirectories(domainDir);
		try {
			MilterHandler handler = newHandler();
			feed(handler, "text/plain; charset=UTF-8", "Mail body\nsig#sig-test#sig\nend");
			RecordingActions actions = new RecordingActions();
			assertEquals(JilterStatus.SMFIS_CONTINUE, handler.eom(actions, new Properties()));
			String body = new String(actions.lastBody, StandardCharsets.UTF_8);
			assertTrue(body.contains("Hallo Maxi Musterfrau!"), "flat fallback must apply; body: " + body);
		} finally {
			try (var walk = Files.walk(domainDir)) {
				walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
			}
		}
	}

	private MilterHandler newHandler() {
		// prototype-scoped bean like production (Application gets a new one per connection)
		return applicationContext.getBean(MilterHandler.class);
	}

	private void feed(MilterHandler handler, String contentType, String bodyText) {
		String[] fromArg = { "mmuster@example.com" };
		assertEquals(JilterStatus.SMFIS_CONTINUE, handler.envfrom(fromArg, new Properties()));
		handler.header("Content-Type", contentType);
		handler.body(java.nio.ByteBuffer.wrap(bodyText.getBytes(StandardCharsets.UTF_8)));
	}

	@Test
	@DisplayName("Spring context boots with the full production wiring")
	void contextBootsWithProductionWiring() {
		assertNotNull(applicationContext.getBean(PersonAttributeResolverService.class));
		assertNotNull(applicationContext.getBean(MilterHandler.class));
		assertNotNull(applicationContext.getBean(freemarker.template.Configuration.class));
	}

	@Test
	@DisplayName("resolver returns LDAP attributes from the embedded server")
	void resolverResolvesFromEmbeddedLdap() {
		Object attributes = personAttributeResolverService.getPersonAttributesByMail("mmuster@example.com");
		assertNotNull(attributes);
		assertInstanceOf(at.universalnet.ldap.api.main.entry.LdapMailAccount.class, attributes);
		assertEquals("Maxi Musterfrau", ((at.universalnet.ldap.api.main.entry.LdapMailAccount) attributes).getDisplayName());
	}

	@Test
	@DisplayName("MilterHandler end-to-end: mark is replaced with LDAP data through the Spring wiring")
	void milterHandlerEndToEnd() throws IOException {
		MilterHandler handler = newHandler();
		feed(handler, "text/plain; charset=UTF-8", "Mail body\nsig#sig-test#sig\nend");
		RecordingActions actions = new RecordingActions();
		assertEquals(JilterStatus.SMFIS_CONTINUE, handler.eom(actions, new Properties()));
		assertEquals(1, actions.replaceBodyCalls);
		String body = new String(actions.lastBody, StandardCharsets.UTF_8);
		assertTrue(body.contains("Hallo Maxi Musterfrau!"), "body: " + body);
		assertTrue(!body.contains("sig#sig-test#sig"), "mark gone: " + body);
	}

	@Test
	@DisplayName("MilterHandler skips mails from foreign domains")
	void milterHandlerSkipsForeignDomain() throws IOException {
		MilterHandler handler = newHandler();
		String[] fromArg = { "someone@other.example" };
		assertEquals(JilterStatus.SMFIS_CONTINUE, handler.envfrom(fromArg, new Properties()));
		handler.header("Content-Type", "text/plain; charset=UTF-8");
		handler.body(java.nio.ByteBuffer.wrap("sig#sig-test#sig".getBytes(StandardCharsets.UTF_8)));
		RecordingActions actions = new RecordingActions();
		assertEquals(JilterStatus.SMFIS_CONTINUE, handler.eom(actions, new Properties()));
		assertEquals(0, actions.replaceBodyCalls);
	}

	@Test
	@DisplayName("prototype scope: two handler instances are independent")
	void handlerIsPrototypeScoped() {
		MilterHandler first = newHandler();
		MilterHandler second = newHandler();
		assertTrue(first != second);
	}

	private static final class RecordingActions implements com.sendmail.jilter.JilterEOMActions {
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
		public void finish(com.sendmail.jilter.JilterStatus status) {
		}
	}

	/**
	 * Embedded UnboundID server reused across the whole test class plus a
	 * dynamic property source so the Spring context sees the real port.
	 */
	static final class EmbeddedServerSupport implements AutoCloseable {

		private final org.springframework.ldap.test.unboundid.EmbeddedLdapServer server;
		private final com.unboundid.ldap.listener.InMemoryDirectoryServer directoryServer;

		private EmbeddedServerSupport(org.springframework.ldap.test.unboundid.EmbeddedLdapServer server,
				com.unboundid.ldap.listener.InMemoryDirectoryServer directoryServer) {
			this.server = server;
			this.directoryServer = directoryServer;
		}

		static EmbeddedServerSupport start() throws Exception {
			org.springframework.ldap.test.unboundid.EmbeddedLdapServer server =
					org.springframework.ldap.test.unboundid.EmbeddedLdapServer
							.withPartitionSuffix("dc=example,dc=com")
							.configurationCustomizer(
									config -> config.setSchema(at.universalnet.ldap.LdapSchemaSupport.extendedSchema()))
							.build();
			server.start();
			com.unboundid.ldap.listener.InMemoryDirectoryServer ds =
					at.universalnet.ldap.LdapSchemaSupport.unwrap(server);

			at.universalnet.ldap.LdapSchemaSupport.importLdif(ds);
			return new EmbeddedServerSupport(server, ds);
		}

		void registerProperties(DynamicPropertyRegistry registry) {
			registry.add("ldap.url", () -> "ldap://localhost:" + directoryServer.getListenPort());
			registry.add("ldap.base", () -> "dc=example,dc=com");
			registry.add("ldap.userDN", () -> "uid=admin,ou=system");
			registry.add("ldap.password", () -> "secret");
			registry.add("ldap.starttls", () -> "false");
			registry.add("ldap.pool.maxTotal", () -> "8");
			registry.add("ldap.pool.maxIdle", () -> "8");
			registry.add("ldap.pool.minIdle", () -> "0");
			registry.add("ldap.pool.maxWaitMillis", () -> "-1");
			registry.add("ldap.pool.testOnBorrow", () -> "true");
			registry.add("ldap.pool.testWhileIdle", () -> "false");
		}

		@Override
		public void close() {
			server.close();
		}
	}
}
