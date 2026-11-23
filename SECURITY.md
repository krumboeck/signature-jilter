# Security policy

## Supported versions

Only the **latest release** is supported (see the releases page). Upgrade to
the newest release before reporting an issue against an older build — the
changelog tells you what changed in between.

## Reporting a vulnerability

Found a security issue in signature-jilter? Please report it privately:

- **Mail:** [office@universalnet.at](mailto:office@universalnet.at)
  (German or English). Please do NOT open a public issue for security
  reports.

Please include: affected version, a minimal description of the issue, the
impact you see, and — if available — reproduction details. We treat incoming
reports confidentially and coordinate a fix and disclosure timeline with
you. For particularly sensitive details you may request our PGP key by mail
first and send the report encrypted.

## Runtime hardening notes

- The provided **Docker image** runs as an unprivileged user, pins its JRE
  base image by digest and carries an interim JVM mitigation for the
  hardware-accelerated `java.util.Base64` decoder vulnerability
  (`-XX:-UseBASE64Intrinsics` via `JDK_JAVA_OPTIONS`), because the milter
  Base64-decodes bytes from the untrusted mail path in process. The
  mitigation line is removed once the pinned base image ships a JRE with the
  upstream fix (any Temurin 21 build **>= 21.0.13.1**).
- The milter protocol itself has no authentication — restrict access to the
  milter port (default 8025) with a packet filter, network isolation or
  encryption as appropriate for your infrastructure.

## No end-to-end guarantee

signature-jilter processes mails in memory and modifies message bodies.
Operators are responsible for the surrounding transport security (MTA to
milter, LDAP TLS) — see the README sections on LDAP SSL/TLS and the Postfix
integration.
