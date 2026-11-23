package at.universalnet.ldap.config;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import jakarta.inject.Inject;
import javax.net.ssl.SSLSocketFactory;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.ldap.core.LdapTemplate;
import org.springframework.ldap.core.support.DefaultTlsDirContextAuthenticationStrategy;
import org.springframework.ldap.core.support.DirContextAuthenticationStrategy;
import org.springframework.ldap.core.support.LdapContextSource;
import org.springframework.ldap.pool2.factory.PooledContextSource;
import org.springframework.ldap.pool2.validation.DefaultDirContextValidator;
import org.springframework.ldap.pool2.validation.DirContextValidator;

@Configuration
@ComponentScan({
	"at.universalnet.ldap.api.main",
	"at.universalnet.ldap.impl.main",
	"at.universalnet.ldap.service"
	})
public class LdapConfig {

	private static final Logger LOG = LoggerFactory.getLogger(LdapConfig.class);

	@Value("${ldap.starttls:true}")
	private boolean startTlsEnabled;

	@Inject
	private SSLSocketFactory sslSocketFactory;
	
	public LdapConfig() {
		super();
	}

	@Bean
	@ConfigurationProperties(prefix = "ldap")
	public LdapContextSourceProperties ldapContextSourceProperties() {
		return new LdapContextSourceProperties();
	}

	@Bean
	public DirContextAuthenticationStrategy ldapAuthTLSStrategy() {
		DefaultTlsDirContextAuthenticationStrategy strategy = new DefaultTlsDirContextAuthenticationStrategy();
		strategy.setSslSocketFactory(sslSocketFactory);
		return strategy;
	}

	@Bean
	public PooledContextSource contextSource() {
		PooledContextSource contextSource = new PooledContextSource(ldapContextSourceProperties().getPool());
		contextSource.setContextSource(contextSourceTarget());
		contextSource.setDirContextValidator(dirContextValidator());
		return contextSource;
	}

	@Bean
	public DirContextValidator dirContextValidator() {
		return new DefaultDirContextValidator();
	}

	@Bean
	public LdapContextSource contextSourceTarget() {
	    LdapContextSource contextSource = new LdapContextSource();
	    LdapContextSourceProperties prop = ldapContextSourceProperties();
	    List<String> urls = prop.getUrls();
	    if (urls.isEmpty()) {
	        // Hard misconfiguration: no URL at all. Fail at startup with a
	        // named cause instead of a broken-behind-the-scenes context
	        // source (silent empty lookups were the historic failure mode).
	        throw new IllegalStateException(
	                "No LDAP URL configured: set the new failover list ldap.urls "
	                + "(comma-separated) or the legacy single key ldap.url.");
	    }
	    if (!prop.isUrlsConfigured()) {
	        LOG.warn("ldap.urls is not configured; using legacy single-key ldap.url. "
	                + "Set ldap.urls to enable LDAP failover (1.3.1).");
	    }
	    // Failover: register ALL URLs with the context source — Spring LDAP
	    // (LdapContextSource.setUrls(String[])) registers every URL with
	    // the JDK provider and the PooledContextSource fails over to the
	    // next URL on connect failure. Base is handled per-URL correctly
	    // (unlike a space-joined single URL via setUrl, which is parsed as
	    // ONE invalid URL — the root cause of silent root-level lookups).
	    contextSource.setUrls(urls.toArray(new String[0]));
	    contextSource.setBase(prop.getBase());
	    contextSource.setUserDn(prop.getUserDN());
	    contextSource.setPassword(prop.getPassword());

	    // Binäre Attribute explizit deklarieren
	    Map<String, Object> env = new HashMap<>();
	    env.put("java.naming.ldap.attributes.binary", "jpegPhoto photo userCertificate thumbnailPhoto");
	    contextSource.setBaseEnvironmentProperties(env);

	    if (isStartTlsCandidate(urls) && startTlsEnabled) {
	    	contextSource.setAuthenticationStrategy(ldapAuthTLSStrategy());
	    }
	    contextSource.setReferral("follow");
	    contextSource.setPooled(false);
	    
	    return contextSource;
	}

	/**
	 * STARTTLS semantics per 1.3.0, extended to the URL list: the TLS
	 * strategy may only be active when NO effective URL is already
	 * ldaps:// (a strategy on an ldaps URL breaks the connection).
	 */
	private boolean isStartTlsCandidate(List<String> urls) {
	    return !urls.isEmpty()
	            && urls.stream().noneMatch(u -> u.startsWith("ldaps"));
	}

	@Bean
	@Qualifier("mainLdapTemplate")
	public LdapTemplate ldapTemplate() {
	    return new LdapTemplate(contextSource());
	}

}
