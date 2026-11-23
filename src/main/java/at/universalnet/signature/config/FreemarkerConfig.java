package at.universalnet.signature.config;

import java.io.File;
import java.io.IOException;
import java.util.TimeZone;

import org.springframework.context.annotation.Bean;

import freemarker.template.Configuration;
import freemarker.template.TemplateExceptionHandler;

@org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
public class FreemarkerConfig {

	private final MilterHandlerProperties properties;

	public FreemarkerConfig(MilterHandlerProperties properties) {
		this.properties = properties;
	}

	@Bean
	public Configuration buildConfiguration() throws IOException {

		// Create your Configuration instance, and specify up to what FreeMarker
		// version (here 2.3.32) do you want to apply the fixes that are not 100%
		// backward-compatible. See the Configuration JavaDoc for details.
		Configuration cfg = new Configuration(Configuration.VERSION_2_3_34);

		// Specify the source where the template files come from. Here I set a
		// plain directory for it, but non-file-system sources are possible too:
		cfg.setDirectoryForTemplateLoading(new File(properties.getDir()));

		// Template cache update delay: how long a cached template (including
		// negative lookups) is considered valid. Configurable via
		// template.update-delay-seconds, default 600 s (10 minutes).
		cfg.setTemplateUpdateDelay(properties.getUpdateDelaySeconds());

		// From here we will set the settings recommended for new projects. These
		// aren't the defaults for backward compatibilty.

		// Set the preferred charset template files are stored in. UTF-8 is
		// a good choice in most applications:
		cfg.setDefaultEncoding("UTF-8");

		// Sets how errors will appear.
		// During web page *development* TemplateExceptionHandler.HTML_DEBUG_HANDLER is better.
		cfg.setTemplateExceptionHandler(TemplateExceptionHandler.RETHROW_HANDLER);

		// Don't log exceptions inside FreeMarker that it will thrown at you anyway:
		cfg.setLogTemplateExceptions(false);

		// Wrap unchecked exceptions thrown during template processing into TemplateException-s:
		cfg.setWrapUncheckedExceptions(true);

		// Do not fall back to higher scopes when reading a null loop variable:
		cfg.setFallbackOnNullLoopVariable(false);

		// To accomodate to how JDBC returns values; see Javadoc!
		cfg.setSQLDateAndTimeTimeZone(TimeZone.getDefault());

		return cfg;
	}

}
