// Jenkinsfile für signature-jilter (jenkins.universalnet.at)
// Am Job-Muster ImapPdfExtract orientiert: deklarative Pipeline auf dem
// java-Node, ein einziger `mvn clean verify`-Lauf deckt Tests, CycloneDX-SBOM
// und OWASP dependency-check ab. Berichte werden als Artefakte archiviert,
// weil htmlpublisher/jacoco/coverage auf diesem Controller nicht installiert
// sind (geprüft: junit ✓). Kein Docker-Build — der Java-Node hat kein Docker;
// Image-Build ist ein separater Schritt.

pipeline {
    agent { label 'java' }

    tools {
        maven 'apache-maven-3.9.5'
    }

    stages {
        stage('Clone repository') {
            steps {
                checkout scm
            }
        }

        stage('Build & Test') {
            steps {
                // Tests + SBOM (cyclonedx) + dependency-check in einem Lauf
                sh 'mvn -B clean verify'
            }
        }
    }

    post {
        always {
            // junit-Plugin installiert und im ImapPdfExtract-Umfeld bewiesen.
            // Ohne allowEmptyResults: fehlende/leere Testberichte machen den
            // Build rot (Tests existieren seit Phase 2, Ref #1).
            junit testResults: '**/target/surefire-reports/TEST-*.xml'

            // Coverage-Trend im Jenkins (coverage-Plugin, installiert 3.3497):
            // parst die JaCoCo-XML aus demselben verify-Lauf. Kein jacoco- oder
            // htmlpublisher-Jenkins-Plugin, kein zweiter Maven-Lauf.
            recordCoverage(
                tools: [[parser: 'JACOCO', pattern: 'target/site/jacoco/jacoco.xml']],
                sourceCodeRetention: 'EVERY_BUILD',
                sourceDirectories: [[path: 'src/main/java']]
            )

            // Berichte als Artefakte statt nicht installierter Publisher-Plugins,
            // mit Fingerprints: Application-Jar, CycloneDX-BOM (target/bom.*)
            // und OWASP-Report (target/dependency-check-report.*).
            archiveArtifacts artifacts: 'target/*.jar,target/bom.*,target/dependency-check-report.*',
                             fingerprint: true
        }
    }
}
