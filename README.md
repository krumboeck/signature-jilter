# Mail signature milter software

## Note
THIS SOFTWARE COMES WITHOUT ANY WARRANTY!

## Description
**signature-filter** is a milter filter based on java which inserts template based signatures to mail messages. For this it searches the mail body for a mark (e.g. sig#template1#sig), which will be replaced with the template (according to the mark). It asks the configured Active Directory Server for the basic informations about the user who owns the "From" address (proxyAddress attribute). The it fills out the template and replace the mark with it.

Voila! Uniform mail signatures for your organization.

## License
* GPL Version 3 or later
* com.sendmail.jilter package use SENDMAIL OPEN SOURCE LICENSE

## Requirements
* Active directory or other LDAP server (e.g. OpenLDAP)
* MTA which supports MILTER (Sendmail, Postfix, ...)
* Java 17 or higher
* Maven (only for build)

## Quick start

Five steps from clone to a signed test mail:

1. **Build** the jar (Java 17+, see *How to build*):
   `mvn -B test -Djacoco.skip=true -Ddependency-check.skip=true -Dcyclonedx.skip=true -Dasciidoctor.skip=true && mvn package -DskipTests`
2. **Create a config** directory `config/` with an `application.properties` (LDAP + domain settings) — see the example block below under *Configure & run*, or copy and adapt `src/main/resources/application.properties`.
3. **Create your templates**: for every template a `<name>.html` and a `<name>.txt` file in a `templates/` directory (see *Create template(s)*).
4. **Run** it — either plain (`java -jar target/signature-jilter-1.4.0.jar`) or with Docker:
   `docker build -t signature-jilter . && docker run -v $PWD/config:/config:ro -v $PWD/templates:/templates:ro -p 8025:8025 signature-jilter`
   (see *Example docker stack configuration* below for the hardened compose setup).
5. **Send a test mail** containing the mark `sig#yourtemplate#sig` through your MTA with `smtpd_milters=inet:localhost:8025` — the signature should appear in place of the mark.

## How to build
**Java 17 or higher** is required (the project targets Java 17 bytecode; the build and tests routinely run on Temurin JDK 21 LTS, which is also the base of the Docker image).

Build jar file with: `mvn install`

Full build with tests (PR gate): `mvn -B test -Djacoco.skip=true -Ddependency-check.skip=true -Dcyclonedx.skip=true -Dasciidoctor.skip=true`

Build docker image with: `docker build -t signature-jilter .` — the provided Dockerfile uses a **hardened runtime base**: Temurin 21 JRE pinned by digest, unprivileged user, and an interim JVM mitigation for the Base64 decoder vulnerability (see `SECURITY.md` and the notes in the Dockerfile). The previous `openjdk:27-ea` base was an early-access build without patch guarantees and is replaced by this hardened line.

## Configure & run
Place an *application.properties* file into a subdirectory named *config* with following content:

```
# Server bind address
# server.address:0.0.0.0

# Server port
# server.port:8025

# Max number of server threads
# server.threads.max:10

# LDAP configuration
ldap.urls=ldap://dc1.example.com:389,ldap://dc2.example.com:389
ldap.base=dc=example,dc=com
ldap.userDN=cn=sign-jitler,ou=users,ou=department,dc=example,dc=com
ldap.password=verysecret

# Enable STARTTLS
# ldap.starttls=true

# LDAP type: ad or ldap
# ldap.object.type=ad

# Filter for objectclass, when using type "ldap"
# ldap.filter.objectclass=inetOrgPerson

# Attribute list, which contain mail address for user (comma separated list)
# ldap.filter.mailAttributes=mail

# Path to all trusted certificates, if you don't want to use the system defaults.
# ssl.ca.file=/path/to/trusted-ca.crt

# Ignore hostname verification when using SSL/TLS
# ssl.ignoreHostname=false

# Directory of all template files
template.dir=/templates

# All domains where the signature should be inserted
template.domains=example.com
```

For all config options please look in the *application.properties* file in */src/main/resources*.

### Create template(s)

For every template you have to create a html and a txt file with the same name, which contains the template in the required format.

Example of txt template:

```
Best regards
*${ldap.displayName}*
${ldap.title}

${ldap.streetAddress}
${ldap.postalCode} ${ldap.l}

E: ${mailAddress}
T: ${ldap.telephoneNumber}
```

Example of html template:

```
<html>
  <head>
    <meta http-equiv="content-type" content="text/html; charset=UTF-8">
    <title>signature template</title>
  </head>
  <body>
    Best regards
    <div class="moz-forward-container">
      <div class="moz-forward-container">
        <div class="moz-signature">
          <table style="margin-left: 6px;" border="0">
            <tbody>
              <tr>
                <td style="width: 120px;">
                    <img src="${ldap:thumbnailPhoto}" class=""></td>
                <td style="width: 380px;">
                  <p><span style="font-family: Arial, Helvetica, sans-serif; font-size: 15px; line-height: 1;">
                     <strong>${ldap.displayName}</strong><br>
                     <span style="color: #808080;">${ldap.title}</span></span></p>
                  <p><span style="font-family: Arial, Helvetica,
                                  sans-serif; font-size: 15px; line-height: 1;">
                       ${ldap.streetAddress}, ${ldap.postalCode} ${ldap.l}</span>
                     <span
                      style="font-family: Arial, Helvetica, sans-serif;
                      font-size: 15px; line-height: 1;"><br>
                      <a href="mailto:${mailAddress}"
                        moz-do-not-send="true">${mailAddress}</a><br>
                      ${ldap.telephoneNumber} </span></p>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    </div>
  </body>
</html>
```

You can simple use the thunderbird composer to create a [file based signature](https://support.mozilla.org/en-US/kb/signatures#w_signatures-stored-in-files).

### Template images via cid() (1.3.0)

Templates can embed image (or any other) files from the template directory
as MIME parts with a Content-ID, so signatures carry their logo without
external links or data-URL bloat. Put the file next to the template, e.g.
`/templates/logo.png`, and reference it in the html template with the
`cid()` method:

```
<img src="cid:${cid('logo.png')}" alt="Logo" style="width: 263px;">
```

Behaviour:

* The file is loaded through the same template path resolution as the
  template itself (multidomain: domain subdirectory first, flat
  `template.dir` root as fallback) — the image sits next to the template
  that uses it.
* The MIME type is detected by Tika on the file bytes; the file extension
  backs a fallback when detection stays silent.
* One part per file per mail: the same file referenced multiple times (or
  from several marks) is embedded once and all `cid:` references share the
  same Content-ID.
* The parts are attached as `multipart/related` inline parts
  (`Content-Disposition: inline`) after the template run, the same way as
  the LDAP photo in `template.photo-mode=cid` mode.
* The interpolated reference carries the FULL Content-ID including the
  domain: `cid()` returns e.g. `template-image.logo.png.<rand>@signature.jilter`,
  so the rendered `src="cid:…"` value matches the part's
  `Content-ID: <…@signature.jilter>` header byte-for-byte after stripping
  the angle brackets — RFC 2392 §2 requires this exact match for clients
  like Nextcloud Mail to resolve the image.
* Missing or unreadable files are NOT an error: `cid()` returns an empty
  string and logs a warning, the mail is never failed. Templates can hide
  the reference with `<#if cid('logo.png')?has_content>…</#if>`.
* Only regular files inside the template directory resolve; traversal
  (`../…`) and absolute paths are rejected.

No new configuration property is required: the `cid` method is always
available in the template data model alongside `toDataUrl` and the
`${photoCid}` placeholder of the photo CID mode.

### LDAP failover (ldap.urls, 1.3.1)

`ldap.url` accepts exactly ONE URL — a space-separated list of two domain
controllers (valid Postfix-LDAP-map syntax) is parsed as a single invalid URL
and lookups silently run against the root. Since 1.3.1 the new key
`ldap.urls` takes the full failover list:

```
# Comma-separated list (properties file) — order = failover order:
ldap.urls=ldap://dc1.example.com:389,ldap://dc2.example.com:389

# or indexed (YAML list form works too):
# ldap.urls[0]=ldap://dc1.example.com:389
# ldap.urls[1]=ldap://dc2.example.com:389
```

Behaviour:

* All URLs are registered with the Spring LDAP `LdapContextSource`
  (`setUrls`); the PooledContextSource connects to the first reachable
  URL and fails over to the next one on connection failure. Base, bind
  credentials and STARTTLS apply to every URL alike.
* **Compatibility:** the legacy single key `ldap.url` keeps working
  unchanged — every existing deployment continues without any config
  change; a WARN names the failover key. When both keys are set,
  `ldap.urls` wins.
* **ldaps://** in the list disables the STARTTLS strategy (same rule as
  1.3.0, applied to the whole list): do not mix ldaps and STARTTLS URLs.
* **No URL configured at all** is a hard startup error naming the keys
  (previously a broken context source produced silent empty lookups).

### Postfix configuration
Add the signature-jilter uri to your *smtpd_milters* in your postfix *main.cf* file:

```
smtpd_milters=inet:localhost:8025
```

### Multidomain templates (optional)

By default all templates live directly in *template.dir* (flat mode). Optionally each domain can get its own template directory:

```
templates/
├── default.txt            # flat fallback / legacy templates
├── default.html
├── example.com/
│   ├── corporate.txt       # templates for mails from example.com
│   └── corporate.html
└── subsidiary.example/
    └── corporate.txt
```

Configuration:

```
# Domains whose mails get a signature (unchanged)
template.domains=example.com,subsidiary.example

# Optional: map alias domains onto the template directory of a main domain
# (comma-separated "alias=maindomain" pairs, empty = no mapping)
template.domain.aliases=mail.example.com=example.com
```

Behaviour:

1. **Mode detection:** if at least one domain from *template.domains* has a subdirectory of the same name below *template.dir*, multidomain mode is active for that domain. Without any subdirectory the flat behaviour is completely unchanged (backward compatible).
2. **Lookup order per mail:** the domain is taken from the *From* address (not from an alias address inside the template mark). Templates are resolved in this order:
   1. alias-mapped domain directory (`template.domain.aliases`, if the sender domain is configured as an alias),
   2. own domain directory (`<template.dir>/<domain>/`),
   3. flat root (`template.dir`) as fallback.
3. **Fallback:** a template missing in the domain directory is looked up in the flat root; if it does not exist there either, the mail is left untouched (template error as before).
4. **Domains without subdirectory:** behave exactly as before — flat root only.
5. **Directory naming:** the subdirectory name is the ASCII domain from the mail's From address. Internationalized domains arrive in the mail as their punycode ASCII form (e.g. `bücher.example` arrives as `xn--bcher-kva.example` — use the punycode string as the directory name); unicode directory names do not match.

### Template name resolution (optional LDAP attribute & default)

The template name for a mail is resolved in this order — the first level that yields a loadable template wins:

1. **Mark (signature parameter):** the template name inside the mark, e.g. `sig#corporate#sig`.
2. **LDAP attribute (optional):** `template.ldap.template.attribute` names an LDAP attribute on the person entry (the address of the mark — alias address if present, otherwise the From address). When the attribute carries a non-blank string value, it overrides the mark's template name. The attribute is read dynamically from the entry objects (any LDAP attribute mapped on the AD or LDAP entry class works, e.g. `extensionAttribute1`, `description`); a missing or empty attribute never fails the mail — the mark's name is kept. Empty/unset configuration key disables the feature (fully backward compatible).
3. **Domain directory (multidomain):** whichever name won (mark or LDAP attribute) is loaded through the normal path resolution — domain subdirectory first, flat `template.dir` root as fallback (see *Multidomain templates* above).
4. **Default (optional):** when the resolved template name cannot be loaded at all and `template.default.name` is configured, the default template is tried through the normal path resolution before the mail is left untouched. Without the key the previous behaviour applies (template error, mail untouched).

Configuration:

```
# Optional: LDAP attribute that overrides the template name from the mark
# (empty/unset = disabled)
template.ldap.template.attribute=extensionAttribute1

# Optional: fallback template when the resolved template name cannot be loaded
# (empty/unset = template error as before)
template.default.name=default
```

Notes:

- When both the mark template and the LDAP attribute exist, the LDAP attribute wins (documented override semantics: directory data takes precedence over the client-side mark).
- A non-string attribute value (e.g. a photo attribute) counts as "not set".
- The override applies per mail/person: different senders can be routed to different templates by their directory data alone, without touching the mail clients.

### Short mark `#signature#` (1.4.0)

Optional second, short mark for end users: instead of `sig#corporate#sig`
they only write `#signature#` — the template is derived from the sender
domain. The classic mark remains completely unchanged: it keeps the
explicit template choice and the optional alias address; enabling or
disabling the short mark never affects it.

Configuration:

```
# Short mark pattern (valid regex). Empty/unset (default) = feature OFF:
# a literal "#signature#" in a mail body stays untouched and existing
# deployments behave byte-identically.
template.mark.default-pattern=#signature#

# Global fallback template for the short mark (sender domains without an
# override below):
template.mark.default-template=acme

# Per-domain templates for the short mark. The key is the sender domain
# after template.domain.aliases mapping (the same effective domain as
# the multidomain template directories). The -overrides segment is
# deliberate: the Spring Boot binder cannot bind a scalar and a map
# under the same property prefix (convention of
# template.photo-mode-overrides).
template.mark.default-template-overrides.example.com=acme
template.mark.default-template-overrides.subsidiary.example=sub-ita
```

Behaviour:

1. **Feature off by default:** with `template.mark.default-pattern` unset or empty, the short mark is not searched at all — existing deployments behave byte-identically.
2. **Template resolution chain** (first hit wins): (1) the `template` named group of the configured pattern, when defined and non-empty, (2) `template.mark.default-template-overrides.<senderDomain>` (sender domain after `template.domain.aliases` mapping), (3) the global `template.mark.default-template`. The `template.ldap.template.attribute` override (see *Template name resolution*) then applies on top, with the same semantics as for the classic mark — a non-blank attribute value on the person of the From address replaces the chain result. Nothing configured → WARN log, the raw mark stays in the text and the mail is delivered unchanged — a mail is never rejected because of the short mark.
3. **Deterministic order, both marks live:** the classic mark pass runs first; the short mark pass then runs over its result. A body carrying both marks gets both replaced. Like the classic mark, only the first occurrence per text part is processed; the short mark reads its person data from the From address (no alias segment). Note: the classic pattern's optional alias segment spans any later `#sig…` text within the same part (pre-existing classic behaviour) — with both marks in one part, write the short mark before the classic mark.
4. **Same render pipeline:** LDAP attributes, `${photoCid}` and the `cid()` directory images work exactly as with the classic mark — `cid()` references carry the full Content-ID incl. `@signature.jilter` (see *Template images via cid()*), and `template.default.name` applies to the short mark's resolved name as well.
5. **Template not loadable:** ERROR log, the raw mark stays visible, the mail is delivered — identical to the classic mark's error behaviour.

Abgrenzung: the classic `sig#…#sig` keeps features the short mark deliberately does not have — the explicit template name in the mark and the optional alias address (and its alternate at-sign). The LDAP template attribute override, however, applies to both marks (on the From person for the short mark).

### Photo embedding (optional: data-URL or CID mode)

The person entry's photo (e.g. the AD `thumbnailPhoto` attribute) can be embedded into html signatures in two ways — configured **globally** and **per template**:

| Mode | Template usage | Result |
|------|----------------|--------|
| `dataurl` (default) | `<img src="${toDataUrl(ldap.thumbnailPhoto)}">` | photo is inlined as a `data:image/jpeg;base64,…` URL — self-contained, no extra MIME part |
| `cid` | `<img src="cid:${photoCid}">` | photo is attached as its own MIME part (`Content-Type: image/jpeg` detected via Tika, `Content-ID: <signature-photo.<rand>@signature.jilter>`, `Content-Disposition: inline`) and referenced by Content-ID — smaller html body, but the message becomes a multipart with the photo part (inside a `multipart/related` together with the html part, see below) |
| `none` | (no photo placeholders) | no photo placeholder is provided at all |

Since 1.2.1 `toDataUrl` also works with the FreeMarker-wrapped attribute value (the 1.2 engine passed a `ByteArrayModel` wrapper into the method, which made `${toDataUrl(ldap.thumbnailPhoto)}` fail with `TemplateModelException` and the photo disappear behind `<#attempt>`/`<#recover>` workarounds).

Configuration:

```
# Global default photo mode: dataurl | cid | none (default: dataurl)
# dataurl keeps 1.2 template behaviour (with the 1.2.1 wrapper fix);
# cid attaches the photo as a MIME part referenced via src="cid:${photoCid}";
# none disables the photoCid placeholder entirely.
# template.photo-mode=dataurl

# Optional per-template override: wins over the global mode for that
# template name (as resolved by the mark / LDAP attribute override). The
# override key carries an explicit -override segment because the Spring
# Boot binder cannot bind a scalar and a map under the same prefix.
# template.photo-mode-overrides.corporate=cid
```

Behaviour:

1. **Mode per mark:** the effective mode for a signature mark is the per-template override (`template.photo-mode-overrides.<name>`) for the resolved template name, falling back to the global `template.photo-mode`.
2. **cid mode:** the data model provides `${photoCid}`; the photo part is placed in a `multipart/related` together with the html part after the template was applied (RFC 2387 — the html root references the images, the images sit next to it; an `alternative(plain, html)` becomes `alternative(plain, related(html, photo))`). The photo is read from the first mapped photo attribute with data (`thumbnailPhoto`, `jpegPhoto`, `photo`); the same image dedupes to ONE part with ONE Content-ID per mail, however many marks reference it.
3. **Fallback without photo:** in `cid` mode, a person without a photo gets an **empty** `photoCid` (the `<img src="cid:">` reference stays dead) and **no** MIME part — the mail is never rejected because of a missing photo. Templates that want a clean fallback can use `<#if photoCid?has_content>…</#if>`.
4. **dataurl/none modes:** the message structure is left completely unchanged (no multipart wrapping, no extra parts).
5. **Per-recipient granularity** is intentionally not implemented: the mode is a property of the template (per mark), not of the recipient — consistent with the template name resolution, where the mark (and optionally its alias address) decides which person data is used.

### Configure mail client
Configure your mail client, so it simply adds a default signature like `sig#template1#sig` to every mail.

In case you want to use an alias address simple add it after the template `sig#template1#alias@example.com#sig` or if you have problems with link detection in your mailclient you could also use `sig#template1#alias%example.com#sig` and set the option  `template.mark.alternate.at.char=%` in your config file.

If you are not happy with any of this, you can also configure your own mark with the config option `template.mark.pattern`. Default value is `sig#(?<template>[^#]*)(#(?<mailAddress>[^#]*))?#sig`.

### Example docker stack configuration

```
  signature_jilter:
    image: signature-jilter:1.1
    read_only: true
    networks:
      - milter_network
    volumes:
      - signature_config:/config:ro
      - signature_templates:/templates:ro
    cap_drop:
      - ALL
    ulimits:
      nproc: 1000
      nofile:
        soft: 1000
        hard: 2000
    deploy:
      mode: replicated
      replicas: 1
      resources:
        limits:
          cpus: '1.0'
          memory: 3072M
        reservations:
          cpus: '0.1'
          memory: 768M

networks:
  milter_network:
    driver: overlay
    attachable: true

volumes:
  signature_config:
  signature_templates:
```

The whole processing is done in memory, so there is no need for any writeable volume. If you have to use `ports` in your config, then you should protect it with a packet filter, network isolation or encryption if required, because milter api does not implement any security by itself.


## Support

If you need commercial support, please visit the website [https://www.universalnet.at](https://www.universalnet.at) or write a mail to [office@universalnet.at](mailto:office@universalnet.at).
