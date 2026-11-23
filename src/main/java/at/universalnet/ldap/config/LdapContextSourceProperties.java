package at.universalnet.ldap.config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ldap.pool2.factory.PoolConfig;

public class LdapContextSourceProperties {

	private static final Logger LOG = LoggerFactory.getLogger(LdapContextSourceProperties.class);

	/**
	 * Failover URLs (new in 1.3.1): every entry must be a complete
	 * ldap:// or ldaps:// URL. Bound from ldap.urls (comma-separated
	 * string or indexed YAML list). When unset, the legacy single
	 * ldap.url string is used instead (backward compatible).
	 */
	private List<String> urls;
	private String url;
	private String base;
	private String userDN;
	private String password;
	private PoolConfig pool;

	public LdapContextSourceProperties() {
		super();
	}

	/**
	 * Effective URLs in failover order. Resolution: ldap.urls when set,
	 * otherwise the legacy ldap.url single string. Blank entries are
	 * dropped. An empty result means misconfiguration — callers must
	 * treat that as a hard error, not silently fall back.
	 */
	public List<String> getUrls() {
		List<String> effective = new ArrayList<>();
		if (urls != null) {
			for (String candidate : urls) {
				if (candidate != null && !candidate.isBlank()) {
					effective.add(candidate.trim());
				}
			}
		}
		if (effective.isEmpty() && url != null && !url.isBlank()) {
			// Legacy single URL (Space-Lists would be an invalid URL —
			// the root cause of silent root-level lookups; a WARN names
			// the failover key now).
			String single = url.trim();
			if (single.contains(" ")) {
				LOG.warn(
						"ldap.url contains a space-separated value ('{}') — Spring LDAP treats this as ONE invalid URL. Configure the failover list via the new ldap.urls key (comma-separated).",
						single);
				Arrays.stream(single.split("\\s+"))
						.filter(part -> !part.isBlank())
						.map(String::trim)
						.forEach(effective::add);
			} else {
				effective.add(single);
			}
		}
		return effective;
	}

	/**
	 * Raw (possibly unset) ldap.urls list — distinguishes "key absent"
	 * from "list empty" so LdapConfig can WARN differently.
	 */
	public boolean isUrlsConfigured() {
		return urls != null;
	}

	public void setUrls(List<String> urls) {
		this.urls = urls;
	}

	public String getUrl() {
		return url;
	}

	public void setUrl(String url) {
		this.url = url;
	}

	public String getBase() {
		return base;
	}

	public void setBase(String base) {
		this.base = base;
	}

	public String getUserDN() {
		return userDN;
	}

	public void setUserDN(String userDN) {
		this.userDN = userDN;
	}

	public String getPassword() {
		return password;
	}

	public void setPassword(String password) {
		this.password = password;
	}

	public PoolConfig getPool() {
		return pool;
	}

	public void setPool(PoolConfig pool) {
		this.pool = pool;
	}

}
