package at.universalnet.signature.config;

import java.nio.file.Paths;

import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.X509ExtendedTrustManager;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import nl.altindag.ssl.SSLFactory;
import nl.altindag.ssl.SSLFactory.Builder;
import nl.altindag.ssl.pem.util.PemUtils;

@Configuration
public class SSLFactoryConfig {

	private static final Logger LOG = LoggerFactory.getLogger(SSLFactoryConfig.class);

	private final String sslCAFile;
	private final boolean ignoreHostname;

	public SSLFactoryConfig(
			@Value("${ssl.ca.file:#{null}}") String sslCAFile,
			@Value("${ssl.ignoreHostname:false}") boolean ignoreHostname) {
		this.sslCAFile = sslCAFile;
		this.ignoreHostname = ignoreHostname;
	}

	@Bean
	public SSLSocketFactory getSSLSocketFactory() {
		if (ignoreHostname) {
			LOG.warn("ssl.ignoreHostname is DEPRECATED and has no effect: the returned factory is the plain "
					+ "JSSE socket factory and the ayza hostname verifier is not applied to it. "
					+ "The LDAP STARTTLS handshake of this application does not perform hostname verification "
					+ "through this setting; use a certificate that matches the LDAP host instead.");
		}

		Builder sslFactoryBuilder = SSLFactory.builder();

		if (sslCAFile != null && !sslCAFile.isEmpty()) {
			X509ExtendedTrustManager trustManager = PemUtils.loadTrustMaterial(Paths.get(sslCAFile));
			sslFactoryBuilder
					.withTrustMaterial(trustManager);
		} else {
			sslFactoryBuilder
					.withSystemTrustMaterial()
					.withDefaultTrustMaterial();
		}

		return sslFactoryBuilder.build().getSslSocketFactory();
	}

}
