# Epic 13: Quarkus

**Goal.** A Quarkus application can use the adapter. Optional; starts after the first release.

**Done when.** A Quarkus application with the extension on its classpath deploys, starts, and completes a task
on ZenBPM, in JVM mode.

**Contract references.** D30. The bpm-crafters repository `process-engine-api-lifecycle-quarkus` provides the
lifecycle for Quarkus.

**What earlier epics must not do, so that this one stays possible.** `zenbpm-client` and `zenbpm-core` use no
Spring type, no reflection beyond Jackson's, and no static state. Their dependencies on gRPC and Jackson are
declared without versions that Quarkus would have to fight; `zenbpm-client` opens its channel
with `Grpc.newChannelBuilder`, which takes whichever transport the classpath offers.

## F13.1 Extension

### S13.1.1 Quarkus extension

- [ ] **Depends on:** S11.2.2.

**Instructions**

1. Add `quarkus/runtime` and `quarkus/deployment` modules.
2. Configuration mapping with the property names of the Spring starter.
3. CDI producers for the API implementations; start and stop bound to the Quarkus lifecycle through `process-engine-api-lifecycle-quarkus`.
4. Port the example to Quarkus.

**Tests**

- A `@QuarkusTest` deploys, starts and completes a service task and a user task against the engine container.

### S13.1.2 Native image

- [ ] **Depends on:** S13.1.1.

**Instructions**

1. Exclude `grpc-netty-shaded` from the extension and depend on `grpc-netty` and `quarkus-netty`: the shaded transport does not build into a native image (VanillaBP adapter decision 61).
2. Register the DTOs for reflection; check the gRPC stubs in a native build.
3. Decide whether native support is promised or best effort.

**Tests**

- The test of S13.1.1 as a native integration test.
