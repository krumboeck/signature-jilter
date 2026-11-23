# Hardened runtime image for signature-jilter.
#
# The image deliberately runs on the stable LTS line (Java 21, Temurin JRE)
# instead of an early-access OpenJDK build: EA builds have no patch
# guarantees and their tags are moving targets. The project compiles to
# Java 17 bytecode (pom.xml <java.version>17</java.version>) — Java 17
# bytecode runs unchanged on 21.
#
# Base image pinned by DIGEST for reproducible, auditable builds. Bump the
# tag together with the digest when moving to a new Temurin release.
#
# Interim mitigation for CVE-2026-114938 ("Java4Shell", disclosed
# 2026-11-17): an unauthenticated heap buffer overflow in the AVX-512-VBMI
# accelerated java.util.Base64 decoder, affecting OpenJDK >= 17.0.6 on
# x86-64 with AVX-512 VBMI. The milter Base64-decodes bytes from the
# untrusted mail path (jakarta.mail MIME decoding; java.util.Base64 on
# LDAP photo attributes), so the vulnerable path is reachable in this
# application. The pinned base JRE (21.0.13+9) does not yet contain the
# upstream fix (needed: 21.0.13.1). Until the pinned base ships a JRE with
# the fix, the ENV line below disables the hardware-accelerated Base64 path
# (recommended by the OpenJDK advisory; other AVX-512 optimizations stay
# intact). REMOVE that ENV line once the digest is bumped to a base
# >= 21.0.13.1.
#
# The base also carries the JSSE/eMudhra root-cert fixes from October 2026
# (Temurin 21.0.13+9 GA).
FROM eclipse-temurin:21.0.13_9-jre@sha256:ca73b4d3961703d6d7830a4361f49ef0478f8f28b39defc07bb72f4cc7f834f6

# Interim mitigation for CVE-2026-114938 (remove when base >= 21.0.13.1):
ENV JDK_JAVA_OPTIONS=-XX:-UseBASE64Intrinsics

RUN groupadd -r app && useradd -r -s /bin/false -g app app

COPY target/*.jar /application.jar

USER app
EXPOSE 8025
VOLUME /config
VOLUME /templates
CMD ["java", "-Xms768m", "-Xmx2048m", "-XX:MaxMetaspaceSize=1024m", "-jar", "/application.jar"]
