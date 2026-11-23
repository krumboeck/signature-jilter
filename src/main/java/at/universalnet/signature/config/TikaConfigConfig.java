package at.universalnet.signature.config;

import org.apache.tika.config.TikaConfig;
import org.apache.tika.detect.Detector;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Provides the Tika detector as an injectable bean so BLOBServiceImpl gets
 * the default Tika detection in production and tests can substitute it.
 */
@Configuration(proxyBeanMethods = false)
public class TikaConfigConfig {

	@Bean
	public Detector tikaDetector() {
		try {
			return new TikaConfig().getDetector();
		} catch (Exception e) {
			throw new IllegalStateException("Cannot initialize Tika configuration", e);
		}
	}
}
