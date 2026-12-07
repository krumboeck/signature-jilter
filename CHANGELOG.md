# Changelog

All notable changes to this project are documented here. The format is based
on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [1.4.2] — 2026-12-04

### Fixed

- Plain-only mails no longer get an orphaned photo part: when the mark is
  replaced ONLY in `text/plain` (plain string body or a multipart without
  any html branch), the cid photo mode does not build the photo MIME part
  at all. `text/plain` can never reference a Content-ID, so the part was
  unavoidably orphaned and showed up as the only visible "attachment" in
  the recipient client. A plain signature has no photo — exactly like the
  old dataurl behaviour, where no image ever appeared in plain. The
  message structure stays what it was (a simple plain mail does not even
  become multipart). Mails with an html branch keep the 1.4.1 behaviour
  unchanged (photo part inside `multipart/related`); the same photo in
  plain and html still dedupes to one part.

## [1.4.1] — 2026-12-04

### Fixed

- CID inline images (photo-cid mode and template `cid()`) now sit in a
  `multipart/related` subtree together with the html part that references
  them (RFC 2387) instead of hanging loose at the alternative/mixed root:
  `alternative(plain, html)` becomes `alternative(plain,
  related(html, images…))`. Mail clients that display root-level CID parts
  as an extra attachment block next to the inline image (Roundcube, Apple
  Mail) no longer show the duplicate. A sender's existing
  `multipart/related` is reused (parts are appended, no nesting); real
  attachments stay untouched siblings; without CID parts the structure is
  byte-identical to before.
- Photo-cid dedupe: the same image in one mail (multipart/alternative with
  the mark in plain AND html) embeds as ONE MIME part with ONE Content-ID —
  every mark replacement references the same `cid:` value. The orphaned
  plain photo part (own CID, no reference) is gone. Images larger than
  1 MiB embed per mark as before (no boxed-list key for megabytes).

## [1.4.0] — 2026-11-23

### Added

- Short mark: `#signature#` (configurable via `template.mark.default-pattern`)
  as a second, end-user friendly mark next to the classic
  `sig#template#sig` — the template is derived from the sender domain
  (per-domain overrides via
  `template.mark.default-template-overrides.<domain>`, global fallback via
  `template.mark.default-template`). The classic mark is unchanged; a body
  carrying both marks gets both replaced. Empty pattern (default) = feature
  off, existing deployments behave byte-identically.
- The LDAP template attribute override (`template.ldap.template.attribute`)
  now applies to the short mark as well, with the same semantics as for the
  classic mark (on the From person, since the short mark has no alias
  segment).

### Fixed

- Inline images referenced through `cid()` and the photo-cid mode now carry
  the full Content-ID including the `@signature.jilter` domain in the
  rendered html, so the `cid:` reference matches the MIME part's
  `Content-ID` header exactly (RFC 2392 §2). Mail clients with strict CID
  matching — such as Nextcloud Mail — previously did not display the
  embedded signature logo; the bytes and structure were intact, only the
  string comparison failed.

## [1.3.2] — 2026-11-23

### Fixed

- Release versioning follow-up for the CID fix (see 1.4.0): the patch was
  released under its own semver bugfix tag instead of reusing the previous
  release tag, so production rollbacks keep a stable image anchor.

## [1.3.1] — 2026-11-19

### Added

- LDAP failover: new key `ldap.urls` accepts a comma-separated (or indexed)
  list of LDAP URLs in failover order, registered with Spring LDAP's
  `LdapContextSource.setUrls()`. The legacy single key `ldap.url` keeps
  working unchanged; when both are set, `ldap.urls` wins. A space-separated
  value in the legacy key is recognized, logged and split.
- No LDAP URL configured at all is now a hard startup error naming both keys
  (previously a broken context source produced silent empty lookups).

## [1.3.0] — 2026-11-18

### Added

- Template images via `cid()`: FreeMarker method
  `src="cid:${cid('logo.png')}"` embeds files from the template directory
  as their own MIME parts (one part per file per mail, path safety enforced,
  MIME type detected by Tika with an extension fallback) — signatures carry
  their logo without external links or data-URL bloat.

### Changed

- `ssl.ignoreHostname` is deprecated and ignored: the setting never had an
  effect on the built-in SSL socket factory; a warning is logged when set.
  Keep it unset.

## [1.2.1] — 2026-11-18

### Added

- Photo CID mode: `template.photo-mode=cid` attaches the person photo
  (first mapped attribute with data: `thumbnailPhoto`, `jpegPhoto`, `photo`)
  as its own MIME part referenced via `${photoCid}` in the template; per
  template overrides via `template.photo-mode-overrides.<name>`. No photo,
  empty placeholder — the mail is never rejected.

### Fixed

- `${toDataUrl(ldap.thumbnailPhoto)}` works on real (FreeMarker-wrapped)
  attribute values: the 1.2 engine passed a `ByteArrayModel` wrapper into
  the method, which made the call throw `TemplateModelException` and the
  photo disappear.

## [1.2.0] — 2026-11-18

### Changed

- Modernized platform: upgrade to Spring Boot 4 / Java 17 baseline, CycloneDX
  SBOM and OWASP dependency-check in the build, CI pipeline.
- Internal rework: MilterHandler split into session, body rewriter and
  template applier; constructor injection; injectable Tika detector.
- Guard against a null body during end-of-message serialization.

## [1.1] — 2026-07-07

### Added

- Optional multidomain mode: per-domain template directories below
  `template.dir` with `template.domain.aliases` mapping and flat-root
  fallback; flat behaviour unchanged.
- Optional template name resolution levels: an LDAP attribute
  (`template.ldap.template.attribute`) overrides the mark's template name; a
  configurable default template (`template.default.name`) is tried before a
  mail is left untouched.
- Dotted configuration keys (`template.mark.pattern`, `template.var.pattern`,
  …) bind reliably via explicit `@Name` annotations.

### Fixed

- Restored binding of the documented dotted template.* keys after the
  configuration class flattening (silent fallback to defaults).

## [1.0] — 2026-06-26

### Added

- Initial public configuration of the project: same engine as the original
  internal 1.0 line (FreeMarker html/txt templates, LDAP person data,
  recursive multipart processing, LDAP over SSL/TLS and STARTTLS with milter
  processing in memory).
