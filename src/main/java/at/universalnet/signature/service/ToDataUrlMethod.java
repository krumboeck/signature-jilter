package at.universalnet.signature.service;

import java.util.Base64;
import java.util.List;

import jakarta.inject.Inject;

import org.springframework.stereotype.Service;

import freemarker.template.TemplateMethodModelEx;
import freemarker.template.TemplateModel;
import freemarker.template.TemplateModelException;
import freemarker.template.utility.DeepUnwrap;

/**
 * FreeMarker method {@code toDataUrl(photo[, filename])} for templates:
 * renders a BLOB (e.g. the LDAP photo attribute) as a
 * {@code data:<mime>;filename=<name>;base64,<b64>} URL for embedding
 * images in HTML signatures.
 *
 * Works with BOTH argument shapes FreeMarker can produce:
 * <ul>
 * <li>raw {@code byte[]} — what a plain Java caller (unit test) passes
 * in,</li>
 * <li>wrapped {@link TemplateModel} — what FreeMarker hands to a
 * {@link TemplateMethodModelEx} during template processing: the engine
 * wraps {@code byte[]} bean properties (e.g. the {@code thumbnailPhoto}
 * getter of the LDAP entry) into a {@link ByteArrayModel} before the
 * method sees them.</li>
 * </ul>
 *
 * The 1.2 implementation only accepted raw {@code byte[]} and threw
 * {@code TemplateModelException("First argument has to be a byte array")}
 * on the wrapped argument, so signatures silently lost their photo
 * (templates had to wrap the call in {@code <#attempt>/<#recover>}).
 */
@Service
public class ToDataUrlMethod implements TemplateMethodModelEx {

	@Inject
	private BLOBService blobService;

	public ToDataUrlMethod() {
		super();
	}

	@Override
	public Object exec(List arguments) throws TemplateModelException {
        if (arguments.size() < 1 || arguments.size() > 2) {
            throw new TemplateModelException("Only one or two arguments");
        }

		byte[] byteArray = unwrapByteArray(arguments.get(0));
		if (byteArray == null) {
			throw new TemplateModelException("First argument has to be a byte array (got "
				+ (arguments.get(0) == null ? "null" : arguments.get(0).getClass().getName()) + ")");
		}

        String filename = "binary.dat";

        if (arguments.size() > 1) {
        	String argFilename = unwrapString(arguments.get(1));
        	if (argFilename == null) {
                throw new TemplateModelException("Second argument has to be a String");
        }
        	filename = argFilename;
        }

		String mimeType = blobService.detectMimeType(byteArray);
		String valueBase64 = Base64.getEncoder().encodeToString(byteArray);
		return "data:" + mimeType + ";filename=" + filename + ";base64," + valueBase64;
	}

	/**
	 * Unwraps a FreeMarker argument into a raw byte[]. Returns null when the
	 * argument is neither a raw byte[] nor a wrapper holding one (e.g. a
	 * ByteArrayModel wrapping the thumbnailPhoto bean property, or a null
	 * wrapper for an absent attribute).
	 *
	 * DeepUnwrap.permissiveUnwrap covers the whole shape spectrum in one
	 * step: raw objects pass through unchanged, all known TemplateModel
	 * wrappers (ByteArrayModel, StringModel, ...) are unwrapped to their
	 * wrapped object. TemplateModelException Freemarker raises on exotic
	 * models is surfaced as the method's own error.
	 */
	private static byte[] unwrapByteArray(Object argument) throws TemplateModelException {
		if (argument == null) {
			return null;
		}
		if (argument instanceof byte[] raw) {
			return raw;
		}
		if (argument instanceof TemplateModel) {
			// ok == true: absent bean values (ldap.thumbnailPhoto?? == false)
			// surface as null instead of an IllegalStateException.
			Object unwrapped = DeepUnwrap.permissiveUnwrap((TemplateModel) argument);
			return unwrapped instanceof byte[] bytes ? bytes : null;
		}
		return null;
	}

	/**
	 * Unwraps the optional filename argument into a raw String. Returns null
	 * for anything that is not a String under the wrapper.
	 */
	private static String unwrapString(Object argument) throws TemplateModelException {
		if (argument == null) {
			return null;
		}
		if (argument instanceof String string) {
			return string;
		}
		if (argument instanceof TemplateModel) {
			Object unwrapped = DeepUnwrap.permissiveUnwrap((TemplateModel) argument);
			return unwrapped instanceof String string ? string : null;
		}
		return null;
	}

}
