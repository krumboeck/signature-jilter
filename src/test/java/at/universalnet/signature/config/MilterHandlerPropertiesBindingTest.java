package at.universalnet.signature.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

/**
 * Binding tests for every documented template.* key of the flat
 * @ConfigurationProperties class, driven through the production Spring Boot
 * binder (the same mechanism @ConfigurationPropertiesScan uses at runtime).
 *
 * Background (Issue #4): since the sj-1-5 refactoring the documented dotted
 * legacy keys (e.g. template.mark.pattern) no longer matched the flat
 * JavaBean fields — property overrides silently fell back to the Java
 * defaults. Explicit @Name annotations on the affected fields keep the
 * documented key forms alive (backward compatible, no key renamed). Each
 * test pins its key with a non-default override value, so any future binding
 * regression fails loudly instead of silently falling back to the defaults.
 */
class MilterHandlerPropertiesBindingTest {

	private MilterHandlerProperties bind(Map<String, Object> properties) {
		StandardEnvironment environment = new StandardEnvironment();
		environment.getPropertySources().addFirst(new MapPropertySource("test", properties));
		Binder binder = new Binder(ConfigurationPropertySources.from(environment.getPropertySources()));
		// Unset keys must yield a bound instance with the Java defaults, not
		// an absent binding — JavaBean initialisation covers that case.
		return binder.bind("template", Bindable.of(MilterHandlerProperties.class))
				.orElseGet(MilterHandlerProperties::new);
	}

	// --- dotted legacy keys affected by the sj-1-5 regression (Issue #4) ---

	@Test
	@DisplayName("template.mark.pattern binds to markPattern")
	void markPatternKeyBinds() {
		Map<String, Object> props = new HashMap<>();
		props.put("template.mark.pattern", "mx#(?<template>[^#]*)#mx");

		assertEquals("mx#(?<template>[^#]*)#mx", bind(props).getMarkPattern());
	}

	@Test
	@DisplayName("template.var.pattern binds to varPattern")
	void varPatternKeyBinds() {
		Map<String, Object> props = new HashMap<>();
		props.put("template.var.pattern", "@\\{([^}]*)\\}");

		assertEquals("@\\{([^}]*)\\}", bind(props).getVarPattern());
	}

	@Test
	@DisplayName("template.html.body.start.pattern binds to htmlBodyStartPattern")
	void htmlBodyStartPatternKeyBinds() {
		Map<String, Object> props = new HashMap<>();
		props.put("template.html.body.start.pattern", "<main[^>]*>");

		assertEquals("<main[^>]*>", bind(props).getHtmlBodyStartPattern());
	}

	@Test
	@DisplayName("template.html.body.end.pattern binds to htmlBodyEndPattern")
	void htmlBodyEndPatternKeyBinds() {
		Map<String, Object> props = new HashMap<>();
		props.put("template.html.body.end.pattern", "</main>");

		assertEquals("</main>", bind(props).getHtmlBodyEndPattern());
	}

	@Test
	@DisplayName("template.update-delay-seconds binds to updateDelaySeconds")
	void updateDelaySecondsKeyBinds() {
		Map<String, Object> props = new HashMap<>();
		props.put("template.update-delay-seconds", "42");

		assertEquals(42, bind(props).getUpdateDelaySeconds());
	}

	// --- single-segment keys of the flat class (regression protection) ---

	@Test
	@DisplayName("template.dir binds to dir")
	void dirKeyBinds() {
		Map<String, Object> props = new HashMap<>();
		props.put("template.dir", "/opt/sig-templates");

		assertEquals("/opt/sig-templates", bind(props).getDir());
	}

	@Test
	@DisplayName("template.domains binds to domains")
	void domainsKeyBinds() {
		Map<String, Object> props = new HashMap<>();
		props.put("template.domains", "subsidiary.example,other.example");

		assertEquals("subsidiary.example,other.example", bind(props).getDomains());
	}

	@Test
	@DisplayName("template.mark.alternate.at.char binds to markAlternateAtChar")
	void markAlternateAtCharKeyBinds() {
		Map<String, Object> props = new HashMap<>();
		props.put("template.mark.alternate.at.char", "%");

		assertEquals("%", bind(props).getMarkAlternateAtChar());
	}

	// --- sj-1-6 keys with explicit @Name (regression protection) ---

	@Test
	@DisplayName("template.ldap.template.attribute binds to ldapTemplateAttribute")
	void ldapTemplateAttributeKeyBinds() {
		Map<String, Object> props = new HashMap<>();
		props.put("template.ldap.template.attribute", "extensionAttribute1");

		assertEquals("extensionAttribute1", bind(props).getLdapTemplateAttribute());
	}

	@Test
	@DisplayName("template.default.name binds to defaultName")
	void defaultNameKeyBinds() {
		Map<String, Object> props = new HashMap<>();
		props.put("template.default.name", "sig-default");

		assertEquals("sig-default", bind(props).getDefaultName());
	}

	// --- all documented keys of the flat class in one source ---

	@Test
	@DisplayName("all template.* keys bind together in one property source")
	void allKeysBindTogether() {
		Map<String, Object> props = new HashMap<>();
		props.put("template.mark.pattern", "mx#(?<template>[^#]*)#mx");
		props.put("template.var.pattern", "@\\{([^}]*)\\}");
		props.put("template.html.body.start.pattern", "<main[^>]*>");
		props.put("template.html.body.end.pattern", "</main>");
		props.put("template.update-delay-seconds", "42");
		props.put("template.dir", "/opt/sig-templates");
		props.put("template.domains", "subsidiary.example,other.example");
		props.put("template.mark.alternate.at.char", "%");
		props.put("template.ldap.template.attribute", "extensionAttribute1");
		props.put("template.default.name", "sig-default");

		MilterHandlerProperties bound = bind(props);
		assertEquals("mx#(?<template>[^#]*)#mx", bound.getMarkPattern());
		assertEquals("@\\{([^}]*)\\}", bound.getVarPattern());
		assertEquals("<main[^>]*>", bound.getHtmlBodyStartPattern());
		assertEquals("</main>", bound.getHtmlBodyEndPattern());
		assertEquals(42, bound.getUpdateDelaySeconds());
		assertEquals("/opt/sig-templates", bound.getDir());
		assertEquals("subsidiary.example,other.example", bound.getDomains());
		assertEquals("%", bound.getMarkAlternateAtChar());
		assertEquals("extensionAttribute1", bound.getLdapTemplateAttribute());
		assertEquals("sig-default", bound.getDefaultName());
	}

	// --- sj-2-1 photo mode keys (Issue #5) ------------------------------------

	@Test
	@DisplayName("template.photo-mode binds to photoMode (default dataurl)")
	void photoModeKeyBinds() {
		Map<String, Object> props = new HashMap<>();
		props.put("template.photo-mode", "cid");

		assertEquals("cid", bind(props).getPhotoMode());
	}

	@Test
	@DisplayName("template.photo-mode-overrides.<name> binds into the per-template overrides")
	void perTemplatePhotoModeKeyBinds() {
		Map<String, Object> props = new HashMap<>();
		props.put("template.photo-mode-overrides.special", "none");

		MilterHandlerProperties bound = bind(props);
		assertEquals("none", bound.getPhotoModeOverrides().get("special"));
		assertEquals("none", bound.effectivePhotoMode("special"), "per-template override must win over the default");
		assertEquals("dataurl", bound.effectivePhotoMode("other"), "other templates keep the global default");
	}

	@Test
	@DisplayName("global mode and per-template overrides bind together in one source")
	void photoModeKeysBindTogether() {
		Map<String, Object> props = new HashMap<>();
		props.put("template.photo-mode", "cid");
		props.put("template.photo-mode-overrides.corporate", "none");
		props.put("template.photo-mode-overrides.plain", "dataurl");

		MilterHandlerProperties bound = bind(props);
		assertEquals("cid", bound.getPhotoMode());
		assertEquals("none", bound.effectivePhotoMode("corporate"), "override must win over the global cid");
		assertEquals("dataurl", bound.effectivePhotoMode("plain"));
		assertEquals("cid", bound.effectivePhotoMode("anything-else"), "others keep the global mode");
	}

	// --- sj-9 short mark keys (Issue #9) ---------------------------------------

	@Test
	@DisplayName("template.mark.default-pattern binds to markDefaultPattern")
	void markDefaultPatternKeyBinds() {
		Map<String, Object> props = new HashMap<>();
		props.put("template.mark.default-pattern", "#signature#");

		assertEquals("#signature#", bind(props).getMarkDefaultPattern());
	}

	@Test
	@DisplayName("template.mark.default-template binds to markDefaultTemplate")
	void markDefaultTemplateKeyBinds() {
		Map<String, Object> props = new HashMap<>();
		props.put("template.mark.default-template", "acme");

		assertEquals("acme", bind(props).getMarkDefaultTemplate());
	}

	@Test
	@DisplayName("template.mark.default-template-overrides.<domain> binds into the per-domain overrides")
	void markDefaultTemplateOverridesKeyBinds() {
		Map<String, Object> props = new HashMap<>();
		props.put("template.mark.default-template-overrides.example.com", "acme");
		props.put("template.mark.default-template-overrides.subsidiary.example", "sub-ita");

		MilterHandlerProperties bound = bind(props);
		assertEquals("acme", bound.getMarkDefaultTemplateOverrides().get("example.com"));
		assertEquals("sub-ita", bound.getMarkDefaultTemplateOverrides().get("subsidiary.example"));
	}

	// --- defaults ---

	@Test
	@DisplayName("unset keys -> Java defaults (backward compatible)")
	void unsetKeysLeaveDefaults() {
		MilterHandlerProperties bound = bind(new HashMap<>());

		assertEquals("sig#(?<template>[^#]*)(#(?<mailAddress>[^#]*))?#sig", bound.getMarkPattern());
		assertEquals("\\$\\{([^\\}]*)\\}", bound.getVarPattern());
		assertEquals("<body[^>]*>\\s*", bound.getHtmlBodyStartPattern());
		assertEquals("\\s*</body>", bound.getHtmlBodyEndPattern());
		assertEquals(600, bound.getUpdateDelaySeconds());
		assertEquals("#null", bound.getMarkAlternateAtChar());
		assertEquals("dataurl", bound.getPhotoMode(), "photo mode default must stay dataurl");
		assertTrue(bound.getPhotoModeOverrides().isEmpty(), "no overrides by default");
		assertTrue(bound.getMarkDefaultTemplateOverrides().isEmpty(), "no short mark overrides by default");
		assertNull(bound.getMarkDefaultPattern(), "short mark pattern default must stay unset (feature OFF)");
		assertNull(bound.getMarkDefaultTemplate(), "short mark default template must stay unset");
		assertNull(bound.getDir());
		assertNull(bound.getDomains());
		assertNull(bound.getLdapTemplateAttribute());
		assertNull(bound.getDefaultName());
	}
}
