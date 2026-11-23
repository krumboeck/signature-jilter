package at.universalnet.signature.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.Name;

/**
 * Configuration of the milter message processing (all template.* and
 * trace.* keys of application.properties).
 *
 * Key names and defaults are unchanged from the previous @Value fields, so
 * existing deployments keep working without any configuration change. The
 * documented dotted key forms (e.g. template.mark.pattern) do not match the
 * flat JavaBean field names, so every multi-segment key carries an explicit
 * {@link Name} annotation that pins it to its documented form (Issue #4);
 * without it, overrides silently fell back to the Java defaults.
 */
@ConfigurationProperties(prefix = "template")
public class MilterHandlerProperties {

	/** Mark pattern that selects template and optional alias address
	 * (config key {@code template.mark.pattern}). */
	@Name("mark.pattern")
	private String markPattern = "sig#(?<template>[^#]*)(#(?<mailAddress>[^#]*))?#sig";

	/** Variable pattern inside the template
	 * (config key {@code template.var.pattern}). */
	@Name("var.pattern")
	private String varPattern = "\\$\\{([^\\}]*)\\}";

	/** Start pattern of the html body extraction
	 * (config key {@code template.html.body.start.pattern}). */
	@Name("html.body.start.pattern")
	private String htmlBodyStartPattern = "<body[^>]*>\\s*";

	/** End pattern of the html body extraction
	 * (config key {@code template.html.body.end.pattern}). */
	@Name("html.body.end.pattern")
	private String htmlBodyEndPattern = "\\s*</body>";

	/** Directory of all template files (flat root). */
	private String dir;

	/** All domains whose mails get a signature (comma separated). */
	private String domains;

	/** Optional alternate at-sign character for alias addresses in the mark
	 * (config key {@code template.mark.alternate.at.char}). */
	@Name("mark.alternate.at.char")
	private String markAlternateAtChar = "#null";

	/** Template cache update delay in seconds (FreeMarker templateUpdateDelay,
	 * config key {@code template.update-delay-seconds}; binds canonically). */
	private int updateDelaySeconds = 600;

	/**
	 * Name of the LDAP attribute whose value provides the template name
	 * (config key {@code template.ldap.template.attribute}). Empty/unset
	 * disables the LDAP template override — fully backward compatible.
	 */
	@Name("ldap.template.attribute")
	private String ldapTemplateAttribute;

	/**
	 * Optional fallback template name (config key
	 * {@code template.default.name}). Used when the resolved template name
	 * (mark or LDAP attribute) cannot be loaded. Empty/unset keeps the
	 * previous behaviour (TemplateException).
	 */
	@Name("default.name")
	private String defaultName;

	/**
	 * Optional REGEX pattern of the short mark (config key
	 * {@code template.mark.default-pattern}, e.g. {@code #signature#},
	 * Issue #9): a second, short mark for end users whose template is
	 * derived from the sender domain instead of being named in the
	 * mark. Empty/unset (DEFAULT) = feature OFF — the literal text (e.g.
	 * a plain {@code #signature#}) stays untouched and existing
	 * deployments behave byte-identically.
	 */
	@Name("mark.default-pattern")
	private String markDefaultPattern;

	/**
	 * Global fallback template name for the short mark (config key
	 * {@code template.mark.default-template}, Issue #9): chain level 3,
	 * used when the default pattern has no {@code template} group value
	 * and the sender domain has no override (level 2). Empty/unset =
	 * the chain ends unresolved: WARN log, raw mark stays in the text,
	 * the mail is delivered unchanged — never rejected.
	 */
	@Name("mark.default-template")
	private String markDefaultTemplate;

	/**
	 * Per-domain template names for the short mark, bound from every
	 * {@code template.mark.default-template-overrides.<domain>} key
	 * (Issue #9): chain level 2. The map key is the sender domain after
	 * {@code template.domain.aliases} mapping (the same effective domain
	 * as the multidomain template directories); a non-blank value takes
	 * precedence over the global {@code template.mark.default-template}.
	 *
	 * The key form deliberately carries the {@code -overrides} segment:
	 * the Spring Boot binder cannot bind a scalar
	 * ({@code template.mark.default-template}) and a map under the same
	 * property name (same convention as
	 * {@code template.photo-mode-overrides}).
	 */
	@Name("mark.default-template-overrides")
	private java.util.Map<String, String> markDefaultTemplateOverrides = new java.util.LinkedHashMap<>();

	/**
	 * How photos (e.g. ldap.thumbnailPhoto) are embedded into signatures
	 * (config key {@code template.photo-mode}, binds canonically). Modes:
	 * <ul>
	 * <li>{@code dataurl} (default): the template calls
	 * {@code ${toDataUrl(ldap.thumbnailPhoto)}} and receives an inline
	 * data-URL — 1.2 behaviour (with the wrapper fix from Issue #5 the
	 * call now works on real templates),</li>
	 * <li>{@code cid}: the photo is attached as its own MIME part with a
	 * Content-ID header; the data model provides the placeholder
	 * {@code photoCid} and the template references it with
	 * {@code <img src="cid:${photoCid}">} — since Issue #8 the placeholder
	 * value carries the full Content-ID including the domain
	 * ({@code Content-ID <signature-photo.<rand>@signature.jilter>}), so
	 * the interpolated {@code cid:} reference and the part header match
	 * exactly (RFC 2392),</li>
	 * <li>{@code none}: no photo placeholder is provided; templates that
	 * still reference {@code toDataUrl}/{@code photoCid} render without
	 * a photo.</li>
	 * </ul>
	 * Per-template override: {@code template.photo-mode-overrides.<name>}
	 * overrides the global mode for that template (see
	 * {@link #getPhotoModeOverrides()}).
	 */
	private String photoMode = "dataurl";

	/**
	 * Per-template photo mode overrides, bound from every
	 * {@code template.photo-mode-overrides.<name>=dataurl|cid|none} key.
	 * The map key is the template name (the name after LDAP attribute
	 * override), the value the photo mode for that template; it takes
	 * precedence over the global {@code template.photo-mode}.
	 *
	 * The key form deliberately differs from the global key
	 * ({@code photo-mode-overrides.<name>} instead of
	 * {@code photo-mode.<name>}): the Spring Boot binder cannot bind a
	 * scalar ({@code template.photo-mode=cid}) and a map
	 * ({@code template.photo-mode.<name>}) under the same property name.
	 */
	private java.util.Map<String, String> photoModeOverrides = new java.util.LinkedHashMap<>();

	public String getMarkPattern() {
		return markPattern;
	}

	public void setMarkPattern(String markPattern) {
		this.markPattern = markPattern;
	}

	public String getVarPattern() {
		return varPattern;
	}

	public void setVarPattern(String varPattern) {
		this.varPattern = varPattern;
	}

	public String getHtmlBodyStartPattern() {
		return htmlBodyStartPattern;
	}

	public void setHtmlBodyStartPattern(String htmlBodyStartPattern) {
		this.htmlBodyStartPattern = htmlBodyStartPattern;
	}

	public String getHtmlBodyEndPattern() {
		return htmlBodyEndPattern;
	}

	public void setHtmlBodyEndPattern(String htmlBodyEndPattern) {
		this.htmlBodyEndPattern = htmlBodyEndPattern;
	}

	public String getDir() {
		return dir;
	}

	public void setDir(String dir) {
		this.dir = dir;
	}

	public String getDomains() {
		return domains;
	}

	public void setDomains(String domains) {
		this.domains = domains;
	}

	public String getMarkAlternateAtChar() {
		return markAlternateAtChar;
	}

	public void setMarkAlternateAtChar(String markAlternateAtChar) {
		this.markAlternateAtChar = markAlternateAtChar;
	}

	public int getUpdateDelaySeconds() {
		return updateDelaySeconds;
	}

	public void setUpdateDelaySeconds(int updateDelaySeconds) {
		this.updateDelaySeconds = updateDelaySeconds;
	}

	public String getLdapTemplateAttribute() {
		return ldapTemplateAttribute;
	}

	public void setLdapTemplateAttribute(String ldapTemplateAttribute) {
		this.ldapTemplateAttribute = ldapTemplateAttribute;
	}

	public String getDefaultName() {
		return defaultName;
	}

	public void setDefaultName(String defaultName) {
		this.defaultName = defaultName;
	}

	public String getMarkDefaultPattern() {
		return markDefaultPattern;
	}

	public void setMarkDefaultPattern(String markDefaultPattern) {
		this.markDefaultPattern = markDefaultPattern;
	}

	public String getMarkDefaultTemplate() {
		return markDefaultTemplate;
	}

	public void setMarkDefaultTemplate(String markDefaultTemplate) {
		this.markDefaultTemplate = markDefaultTemplate;
	}

	public java.util.Map<String, String> getMarkDefaultTemplateOverrides() {
		return markDefaultTemplateOverrides;
	}

	public void setMarkDefaultTemplateOverrides(java.util.Map<String, String> markDefaultTemplateOverrides) {
		this.markDefaultTemplateOverrides = markDefaultTemplateOverrides;
	}

	public String getPhotoMode() {
		return photoMode;
	}

	public void setPhotoMode(String photoMode) {
		this.photoMode = photoMode;
	}

	public java.util.Map<String, String> getPhotoModeOverrides() {
		return photoModeOverrides;
	}

	public void setPhotoModeOverrides(java.util.Map<String, String> photoModeOverrides) {
		this.photoModeOverrides = photoModeOverrides;
	}

	/**
	 * Effective photo mode for one template: the per-template override
	 * ({@code template.photo-mode.<name>}) wins over the global
	 * {@code template.photo-mode}. Unknown/blank values fall back to the
	 * global mode.
	 */
	public String effectivePhotoMode(String templateName) {
		if (templateName != null && photoModeOverrides != null) {
			String override = photoModeOverrides.get(templateName);
			if (override != null && !override.isBlank()) {
				return override;
			}
		}
		return photoMode;
	}
}
