package at.universalnet.ldap.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.ldap.core.support.DefaultTlsDirContextAuthenticationStrategy;
import org.springframework.ldap.core.support.DirContextAuthenticationStrategy;
import org.springframework.ldap.core.support.LdapContextSource;

/**
 * Unit tests for the LDAP failover URL list (1.3.1).
 *
 * Binding is driven through the production Spring Boot Binder (the same
 * mechanism @ConfigurationProperties uses at runtime), so the tests pin
 * both key forms:
 *   - ldap.urls[0] / ldap.urls[1] / ... (indexed list, failover in order)
 *   - ldap.urls as comma-separated string (properties-file form)
 * plus the legacy single key ldap.url (backward compatibility) and the
 * failure mode with no URL at all.
 *
 * LdapConfig.contextSourceTarget() calls the @Bean method
 * ldapContextSourceProperties() directly — at runtime the CGLIB proxy of
 * the @Configuration class returns the bound singleton; in this unit
 * test an anonymous subclass overrides the method with the bound
 * instance (no Spring context needed). The failover runtime behaviour
 * (first URL down -> connect to the next) is provided by Spring LDAP /
 * the JNDI provider over the registered URL list; these tests pin the
 * API contract it builds on: setUrls receives the full ordered list,
 * base and auth are handled per context source, not per-URL string
 * joining (the setUrl single-string trap that silently ran lookups
 * against the root).
 */
class LdapFailoverConfigurationTest {

	// --- Spring Boot Binder (production binding mechanism) -----------------

	private LdapContextSourceProperties bind(Map<String, Object> properties) {
		StandardEnvironment environment = new StandardEnvironment();
		environment.getPropertySources().addFirst(new MapPropertySource("test", properties));
		Binder binder = new Binder(ConfigurationPropertySources.from(environment.getPropertySources()));
		return binder.bind("ldap", Bindable.of(LdapContextSourceProperties.class))
				.orElseGet(LdapContextSourceProperties::new);
	}

	private static Map<String, Object> baseProps() {
		Map<String, Object> props = new HashMap<>();
		props.put("ldap.base", "dc=example,dc=com");
		props.put("ldap.userDN", "uid=admin,ou=system");
		props.put("ldap.password", "secret");
		return props;
	}

	@Test
	@DisplayName("ldap.urls[0..n] binds to the ordered failover list")
	void indexedUrlsBindInOrder() {
		Map<String, Object> props = baseProps();
		props.put("ldap.urls[0]", "ldap://dc1.example.com:389");
		props.put("ldap.urls[1]", "ldap://dc2.example.com:389");

		List<String> urls = bind(props).getUrls();
		assertEquals(Arrays.asList("ldap://dc1.example.com:389", "ldap://dc2.example.com:389"), urls,
				"URLs must keep the configured order (failover sequence)");
	}

	@Test
	@DisplayName("ldap.urls as comma-separated string splits into the list")
	void commaSeparatedUrlsBind() {
		Map<String, Object> props = baseProps();
		props.put("ldap.urls", "ldap://dc1.example.com:389,ldap://dc2.example.com:389");

		assertEquals(Arrays.asList("ldap://dc1.example.com:389", "ldap://dc2.example.com:389"),
				bind(props).getUrls());
	}

	@Test
	@DisplayName("blank entries in ldap.urls are dropped (no half-configured URLs)")
	void blankEntriesDropped() {
		Map<String, Object> props = baseProps();
		props.put("ldap.urls", " ldap://dc1.example.com:389 , ,ldap://dc2.example.com:389");

		assertEquals(Arrays.asList("ldap://dc1.example.com:389", "ldap://dc2.example.com:389"),
				bind(props).getUrls());
	}

	@Test
	@DisplayName("legacy ldap.url alone still works (single-URL fallback, backward compatible)")
	void legacySingleUrlFallback() {
		Map<String, Object> props = baseProps();
		props.put("ldap.url", "ldap://dc1.example.com:389");

		LdapContextSourceProperties bound = bind(props);
		assertEquals(List.of("ldap://dc1.example.com:389"), bound.getUrls());
		assertFalse(bound.isUrlsConfigured(), "legacy-only config must be detectable for the WARN");
	}

	@Test
	@DisplayName("ldap.urls wins over legacy ldap.url when both are set")
	void urlsKeyWinsOverLegacy() {
		Map<String, Object> props = baseProps();
		props.put("ldap.urls", "ldap://dc-new.example.com:389");
		props.put("ldap.url", "ldap://dc-old.example.com:389");

		assertEquals(List.of("ldap://dc-new.example.com:389"), bind(props).getUrls(),
				"the failover list must win over the legacy single key");
	}

	@Test
	@DisplayName("no URL configured at all -> empty list (hard error in LdapConfig)")
	void noUrlYieldsEmptyList() {
		LdapContextSourceProperties bound = bind(baseProps());
		assertNotNull(bound);
		assertTrue(bound.getUrls().isEmpty(), "no URL key must produce an empty effective list");
	}

	@Test
	@DisplayName("LdapConfig.contextSourceTarget() fails fast when no URL is configured")
	void contextSourceTargetFailsWithoutUrl() throws Exception {
		LdapConfig config = newConfig(baseProps());

		IllegalStateException e = assertThrows(IllegalStateException.class,
				() -> config.contextSourceTarget());
		assertTrue(e.getMessage().contains("ldap.urls"), "the error must name the new key");
	}

	@Test
	@DisplayName("LdapConfig.contextSourceTarget() registers the full ordered URL list via setUrls")
	void contextSourceTargetRegistersFailoverUrls() throws Exception {
		Map<String, Object> props = baseProps();
		props.put("ldap.urls", "ldap://dc1.example.com:389,ldap://dc2.example.com:389");
		LdapConfig config = newConfig(props);

		LdapContextSource target = config.contextSourceTarget();

		assertEquals(Arrays.asList("ldap://dc1.example.com:389", "ldap://dc2.example.com:389"),
				Arrays.asList(target.getUrls()), "setUrls must have received the full list in order");
		assertEquals("dc=example,dc=com", target.getBaseLdapPathAsString(),
				"base must be set independently of the URLs");
	}

	@Test
	@DisplayName("legacy ldap.url config keeps working end-to-end through the context source")
	void legacyConfigStillBuildsContextSource() throws Exception {
		Map<String, Object> props = baseProps();
		props.put("ldap.url", "ldap://dc1.example.com:389");
		LdapConfig config = newConfig(props);

		LdapContextSource target = config.contextSourceTarget();
		assertEquals(List.of("ldap://dc1.example.com:389"), Arrays.asList(target.getUrls()),
				"legacy config must map to a one-entry URL list");
	}

	@Test
	@DisplayName("STARTTLS strategy stays active for plain ldap:// lists")
	void startTlsActiveForPlainLdapList() throws Exception {
		Map<String, Object> props = baseProps();
		props.put("ldap.urls", "ldap://dc1.example.com:389,ldap://dc2.example.com:389");
		LdapConfig config = newConfig(props);

		LdapContextSource target = config.contextSourceTarget();
		assertTrue(authenticationStrategyOf(target) instanceof DefaultTlsDirContextAuthenticationStrategy,
				"STARTTLS strategy must be set for ldap:// URLs");
	}

	@Test
	@DisplayName("STARTTLS strategy stays inactive when any URL is ldaps://")
	void startTlsInactiveForLdapsUrl() throws Exception {
		Map<String, Object> props = baseProps();
		props.put("ldap.urls", "ldap://dc1.example.com:389,ldaps://dc2.example.com:636");
		LdapConfig config = newConfig(props);

		LdapContextSource target = config.contextSourceTarget();
		assertFalse(authenticationStrategyOf(target) instanceof DefaultTlsDirContextAuthenticationStrategy,
				"ldaps:// in the list must disable the STARTTLS strategy (default SIMPLE strategy instead)");
	}

	// --- helpers -----------------------------------------------------------

	/**
	 * LdapConfig instance whose @Bean method returns the properties bound
	 * from the given map by the production Spring Boot binder — mirrors
	 * the CGLIB proxy behaviour of the @Configuration class at runtime.
	 * starttls is enabled (production default), the SSL socket factory is
	 * the JSSE default. The pool config gets a non-null default (bound by
	 * Spring at runtime, irrelevant for the target context source).
	 */
	private static LdapConfig newConfig(Map<String, Object> propertyMap) throws Exception {
		LdapContextSourceProperties bound = bindProperties(propertyMap);
		if (bound.getPool() == null) {
			bound.setPool(new org.springframework.ldap.pool2.factory.PoolConfig());
		}
		LdapConfig config = new LdapConfig() {
			@Override
			public LdapContextSourceProperties ldapContextSourceProperties() {
				return bound;
			}
		};
		Field sslField = findField(LdapConfig.class, "sslSocketFactory");
		sslField.setAccessible(true);
		sslField.set(config, javax.net.ssl.SSLSocketFactory.getDefault());
		Field tlsField = findField(LdapConfig.class, "startTlsEnabled");
		tlsField.setAccessible(true);
		// production default of @Value("${ldap.starttls:true}"); without Spring
		// the boolean field would silently default to false and weaken the
		// STARTTLS tests.
		tlsField.setBoolean(config, true);
		return config;
	}

	private static LdapContextSourceProperties bindProperties(Map<String, Object> properties) {
		StandardEnvironment environment = new StandardEnvironment();
		environment.getPropertySources().addFirst(new MapPropertySource("test", properties));
		Binder binder = new Binder(ConfigurationPropertySources.from(environment.getPropertySources()));
		return binder.bind("ldap", Bindable.of(LdapContextSourceProperties.class))
				.orElseGet(LdapContextSourceProperties::new);
	}

	private static Field findField(Class<?> type, String name) {
		Class<?> current = type;
		while (current != null) {
			try {
				return current.getDeclaredField(name);
			} catch (NoSuchFieldException e) {
				current = current.getSuperclass();
			}
		}
		throw new IllegalStateException("No field '" + name + "' on " + type.getName());
	}

	private static DirContextAuthenticationStrategy authenticationStrategyOf(LdapContextSource target)
			throws Exception {
		Field field = findField(target.getClass(), "authenticationStrategy");
		field.setAccessible(true);
		return (DirContextAuthenticationStrategy) field.get(target);
	}
}
