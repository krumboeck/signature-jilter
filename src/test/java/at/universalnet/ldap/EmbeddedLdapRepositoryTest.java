package at.universalnet.ldap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.IncorrectResultSizeDataAccessException;
import org.springframework.ldap.core.LdapTemplate;
import org.springframework.ldap.core.support.LdapContextSource;
import org.springframework.ldap.test.unboundid.EmbeddedLdapServer;

import com.unboundid.ldap.listener.InMemoryDirectoryServer;
import com.unboundid.ldap.sdk.Entry;
import com.unboundid.ldif.LDIFReader;

import at.universalnet.ldap.api.main.entry.ActiveDirectoryUser;
import at.universalnet.ldap.api.main.entry.LdapMailAccount;
import at.universalnet.ldap.api.main.repo.ActiveDirectoryUserRepository;
import at.universalnet.ldap.api.main.repo.LdapMailAccountRepository;
import at.universalnet.ldap.impl.main.repo.ActiveDirectoryUserRepositoryImpl;
import at.universalnet.ldap.impl.main.repo.LdapMailAccountRepositoryImpl;
import at.universalnet.ldap.service.LdapMailAccountContextMapper;
import at.universalnet.ldap.service.PersonAttributeResolverServiceImpl;

/**
 * Embedded-LDAP tests (UnboundID in-memory server via spring-ldap-test):
 * repository queries for both branches (ldap.object.type=ldap and =ad)
 * against LDIF test data with fictitious accounts. No Spring context —
 * collaborators are wired manually via reflection like the unit tests.
 */
class EmbeddedLdapRepositoryTest {

	private static final String BASE_DN = "dc=example,dc=com";

	private EmbeddedLdapServer server;
	private InMemoryDirectoryServer directoryServer;
	private LdapTemplate ldapTemplate;
	private LdapMailAccountRepositoryImpl mailAccountRepository;
	private ActiveDirectoryUserRepositoryImpl activeDirectoryUserRepository;

	@BeforeEach
	void setUp() throws Exception {
		// configurationCustomizer: relaxed schema for custom attributes.
		// mailAddresses is not part of the standard inetOrgPerson schema, so
		// the custom attribute type is merged into the standard schema.
		server = EmbeddedLdapServer.withPartitionSuffix(BASE_DN)
				.configurationCustomizer(config -> {
					config.setSchema(LdapSchemaSupport.extendedSchema());
				})
				.build();
		server.start();
		directoryServer = LdapSchemaSupport.unwrap(server);

		LdapSchemaSupport.importLdif(directoryServer);

		LdapContextSource contextSource = new LdapContextSource();
		contextSource.setUrl("ldap://localhost:" + directoryServer.getListenPort());
		contextSource.setBase(BASE_DN);
		contextSource.setUserDn("uid=admin,ou=system");
		contextSource.setPassword("secret");
		contextSource.afterPropertiesSet();
		ldapTemplate = new LdapTemplate(contextSource);

		mailAccountRepository = new LdapMailAccountRepositoryImpl(mapperWithDefaults(), "inetOrgPerson",
				"mail,mailAddresses");
		inject(mailAccountRepository, "ldapTemplate", ldapTemplate);

		activeDirectoryUserRepository = new ActiveDirectoryUserRepositoryImpl();
		inject(activeDirectoryUserRepository, "ldapTemplate", ldapTemplate);
	}

	@AfterEach
	void tearDown() {
		if (server != null) {
			server.close();
		}
	}

	/**
	 * Creates the context mapper with the default attribute names applied to
	 * its @Value fields (no Spring context in this test — the defaults are
	 * read from the @Value annotations so they stay in sync with production).
	 */
	private static LdapMailAccountContextMapper mapperWithDefaults() {
		LdapMailAccountContextMapper mapper = new LdapMailAccountContextMapper();
		for (Field field : LdapMailAccountContextMapper.class.getDeclaredFields()) {
			org.springframework.beans.factory.annotation.Value annotation = field
					.getAnnotation(org.springframework.beans.factory.annotation.Value.class);
			if (annotation == null) {
				continue;
			}
			String expression = annotation.value(); // ${key:default}
			int colon = expression.indexOf(':');
			int end = expression.lastIndexOf('}');
			String defaultValue = (colon >= 0 && end > colon) ? expression.substring(colon + 1, end) : null;
			if (defaultValue == null) {
				continue;
			}
			try {
				field.setAccessible(true);
				field.set(mapper, defaultValue);
			} catch (ReflectiveOperationException e) {
				throw new IllegalStateException("Cannot apply default to " + field.getName(), e);
			}
		}
		return mapper;
	}

	/** Standard schema extended by the custom attribute mailAddresses. */
	// (moved to LdapSchemaSupport — see there)

	private static void inject(Object target, String fieldName, Object value) {
		setField(target, fieldName, value);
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

	@Test
	@DisplayName("ldap branch: findByMail resolves account via primary mail attribute")
	void findByMailPrimaryAttribute() {
		LdapMailAccount account = mailAccountRepository.findByMail("mmuster@example.com");
		assertNotNull(account);
		assertEquals("mmuster", account.getUid());
		assertEquals("Maxi Musterfrau", account.getDisplayName());
		assertEquals("Teamleitung", account.getTitle());
		assertEquals("42", account.getDepartmentNumber());
	}

	@Test
	@DisplayName("ldap branch: findByMail resolves account via secondary attribute (comma list)")
	void findByMailSecondaryAttribute() {
		// paramMailAttributes = "mail,mailAddresses" -> second attribute matches
		LdapMailAccount account = mailAccountRepository.findByMail("maxi.musterfrau@example.com");
		assertNotNull(account);
		assertEquals("mmuster", account.getUid());
	}

	@Test
	@DisplayName("ldap branch: unknown address -> IncorrectResultSizeDataAccessException")
	void findByMailUnknownAddressThrows() {
		assertThrows(IncorrectResultSizeDataAccessException.class,
				() -> mailAccountRepository.findByMail("nobody@example.com"));
	}

	@Test
	@DisplayName("ldap branch: mapper maps binary jpegPhoto and multi-valued mailAddresses")
	void contextMapperMapsBinaryAndMultiValue() {
		LdapMailAccount account = mailAccountRepository.findByMail("mmuster@example.com");
		assertNotNull(account.getJpegPhoto());
		assertTrue(account.getJpegPhoto().length > 0);
		assertNotNull(account.getMailAddresses());
		assertTrue(account.getMailAddresses().contains("mmuster@example.com"));
		assertTrue(account.getMailAddresses().contains("maxi.musterfrau@example.com"));
	}

	@Test
	@DisplayName("ad branch: findByMail resolves user via proxyAddresses (smtp: prefix)")
	void adBranchResolvesViaProxyAddresses() {
		ActiveDirectoryUser user = activeDirectoryUserRepository.findByMail("anna.admin@example.com");
		assertNotNull(user);
		assertEquals("Anna Admin", user.getDisplayName());
		assertEquals("aadmin", user.getsAMAccountName());
	}

	@Test
	@DisplayName("ad branch: findByMail resolves user via plain mail attribute")
	void adBranchResolvesViaMail() {
		ActiveDirectoryUser user = activeDirectoryUserRepository.findByMail("aadmin@example.com");
		assertNotNull(user);
		assertEquals("Administratorin", user.getTitle());
	}

	@Test
	@DisplayName("ad branch: unknown address -> IncorrectResultSizeDataAccessException from ODM findOne")
	void adBranchUnknownThrows() {
		assertThrows(IncorrectResultSizeDataAccessException.class,
				() -> activeDirectoryUserRepository.findByMail("nobody@example.com"));
	}

	@Test
	@DisplayName("resolver ldap branch routes to LdapMailAccountRepository")
	void resolverLdapBranch() {
		PersonAttributeResolverServiceImpl resolver = new PersonAttributeResolverServiceImpl("ldap",
				adRepoStub(mail -> {
					throw new UnsupportedOperationException("ad branch must not be used");
				}),
				ldapRepoStub(mail -> mailAccountRepository.findByMail(mail)));

		Object attributes = resolver.getPersonAttributesByMail("mmuster@example.com");
		assertTrue(attributes instanceof LdapMailAccount);
		assertEquals("Maxi Musterfrau", ((LdapMailAccount) attributes).getDisplayName());
	}

	@Test
	@DisplayName("resolver ad branch routes to ActiveDirectoryUserRepository")
	void resolverAdBranch() {
		PersonAttributeResolverServiceImpl resolver = new PersonAttributeResolverServiceImpl("ad",
				adRepoStub(mail -> activeDirectoryUserRepository.findByMail(mail)),
				ldapRepoStub(mail -> {
					throw new UnsupportedOperationException("ldap branch must not be used");
				}));

		Object attributes = resolver.getPersonAttributesByMail("aadmin@example.com");
		assertTrue(attributes instanceof ActiveDirectoryUser);
		assertEquals("Anna Admin", ((ActiveDirectoryUser) attributes).getDisplayName());
	}

	@Test
	@DisplayName("resolver default (unset type) falls back to ad branch")
	void resolverDefaultFallsBackToAd() {
		// In a Spring context @Value("${ldap.object.type:default}") yields "default"
		// when the property is missing — that is the fallback state to test here.
		PersonAttributeResolverServiceImpl resolver = new PersonAttributeResolverServiceImpl("default",
				adRepoStub(mail -> activeDirectoryUserRepository.findByMail(mail)),
				ldapRepoStub(mail -> {
					throw new UnsupportedOperationException("ldap branch must not be used");
				}));

		Object attributes = resolver.getPersonAttributesByMail("aadmin@example.com");
		assertTrue(attributes instanceof ActiveDirectoryUser);
	}

	/** Stub for LdapMailAccountRepository (not a functional interface). */
	private static LdapMailAccountRepository ldapRepoStub(java.util.function.Function<String, LdapMailAccount> findByMail) {
		return (LdapMailAccountRepository) java.lang.reflect.Proxy.newProxyInstance(
				LdapMailAccountRepository.class.getClassLoader(),
				new Class<?>[] { LdapMailAccountRepository.class },
				(proxy, method, args) -> {
					if ("findByMail".equals(method.getName())) {
						return findByMail.apply((String) args[0]);
					}
					throw new UnsupportedOperationException(method.getName() + " not stubbed");
				});
	}

	/** Stub for ActiveDirectoryUserRepository (not a functional interface). */
	private static ActiveDirectoryUserRepository adRepoStub(
			java.util.function.Function<String, ActiveDirectoryUser> findByMail) {
		return (ActiveDirectoryUserRepository) java.lang.reflect.Proxy.newProxyInstance(
				ActiveDirectoryUserRepository.class.getClassLoader(),
				new Class<?>[] { ActiveDirectoryUserRepository.class },
				(proxy, method, args) -> {
					if ("findByMail".equals(method.getName())) {
						return findByMail.apply((String) args[0]);
					}
					throw new UnsupportedOperationException(method.getName() + " not stubbed");
				});
	}
}
