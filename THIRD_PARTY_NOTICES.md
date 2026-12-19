# Third-party dependencies and licenses

OpenNotes does not include or reuse third-party product branding or reference screenshots in its UI. Runtime dependencies are resolved from their upstream AndroidX/Maven artifacts:

| Dependency | Version | License |
| --- | --- | --- |
| AndroidX Activity | 1.13.0 | Apache License 2.0 |
| AndroidX Core | 1.19.1 | Apache License 2.0 |
| AndroidX Ink authoring, brushes, geometry, native loader, rendering, storage, and strokes | 1.1.0-alpha14 | Apache License 2.0 |
| Android Gradle Plugin | 9.5.3 | Apache License 2.0 |
| Gradle Wrapper/distribution | 9.9.3 | Apache License 2.0 |
| JUnit | 4.13.2 (tests only) | EPL 1.0 |

The wrapper JAR is the standard Gradle wrapper artifact. No source from the external Android sample repository used during API research was copied into OpenNotes. Transitive dependency versions are selected by Gradle metadata; inspect the resolved dependency report when updating the toolchain.
