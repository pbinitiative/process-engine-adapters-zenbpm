---
title: ZenBPM Quickstart
---

A Spring Boot application that deploys a process on [ZenBPM](https://github.com/pbinitiative/zenbpm), starts it, and does its one task. The files below are complete. They are those of [examples/quickstart][project], which the CI of the adapter builds and runs.

You need JDK 21 or newer, Maven 3.6.3 or newer, and Docker.

# Until the first release

The adapter and the build of ZenBPM it needs are not published yet, so make both from the repository of the adapter. This needs git and make as well, and takes some minutes, once.

```bash
git clone https://github.com/pbinitiative/process-engine-adapters-zenbpm.git
cd process-engine-adapters-zenbpm
bin/build-engine-image.sh
./mvnw install -DskipTests -DskipITs -DskipExamples
cd ..
```

The first script makes the Docker image, and Maven puts the adapter into your local repository. When you pull a newer version of the clone, run both again, and compare the version in the `pom.xml` below with `revision` in that of the clone.

# Start the engine

```bash
docker run --detach --name zenbpm --publish 127.0.0.1:8080:8080 --publish 127.0.0.1:9090:9090 zenbpm:a1c174fe0ba2
```

Port 8080 is the REST API, and 9090 the stream that brings the tasks. The engine has no login, so the command opens both to this machine only. It keeps its data in the container.

# Create the project

Make a folder `greeting` with these five files.

`pom.xml`:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 http://maven.apache.org/xsd/maven-4.0.0.xsd">
  <modelVersion>4.0.0</modelVersion>

  <parent>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-parent</artifactId>
    <version>4.1.0</version>
    <relativePath/>
  </parent>

  <groupId>com.example</groupId>
  <artifactId>greeting</artifactId>
  <version>1.0-SNAPSHOT</version>

  <properties>
    <java.version>21</java.version>
    <zenbpm-adapter.version>2026.12.1-SNAPSHOT</zenbpm-adapter.version>
  </properties>

  <dependencyManagement>
    <dependencies>
      <dependency>
        <groupId>org.pbinitiative.zenbpm</groupId>
        <artifactId>process-engine-adapter-zenbpm-bom</artifactId>
        <version>${zenbpm-adapter.version}</version>
        <type>pom</type>
        <scope>import</scope>
      </dependency>
    </dependencies>
  </dependencyManagement>

  <dependencies>
    <dependency>
      <groupId>org.pbinitiative.zenbpm</groupId>
      <artifactId>process-engine-adapter-zenbpm-spring-boot-starter</artifactId>
    </dependency>

    <!-- For process tests. -->
    <dependency>
      <groupId>dev.bpm-crafters.process-engine-api-testing</groupId>
      <artifactId>process-engine-api-testing-jgiven</artifactId>
      <scope>test</scope>
    </dependency>
    <dependency>
      <groupId>org.pbinitiative.zenbpm</groupId>
      <artifactId>process-engine-adapter-zenbpm-testing</artifactId>
      <scope>test</scope>
    </dependency>
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-test</artifactId>
      <scope>test</scope>
    </dependency>
  </dependencies>

  <build>
    <plugins>
      <plugin>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-maven-plugin</artifactId>
      </plugin>
    </plugins>
  </build>
</project>
```

The BOM has the versions of the adapter and of the Process Engine API. The three dependencies for tests are there for [the testing page](testing-zenbpm.md).

`src/main/resources/application.yml`:

```yaml
spring:
  application:
    name: greeting

dev:
  bpm-crafters:
    process-api:
      adapter:
        zenbpm:
          enabled: true
          engine:
            rest-address: http://localhost:8080
            grpc-address: localhost:9090
          service-tasks:
            delivery-strategy: SUBSCRIPTION
          user-tasks:
            delivery-strategy: SCHEDULED
```

[The reference page](reference-zenbpm.md#configuration-overview) has the other properties.

`src/main/resources/greeting.bpmn`:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:zenbpm="http://zenbpm.pbinitiative.org/1.0" id="greeting-definitions" targetNamespace="http://bpmn.io/schema/bpmn"
    xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI"
    xmlns:dc="http://www.omg.org/spec/DD/20100524/DC"
    xmlns:di="http://www.omg.org/spec/DD/20100524/DI">
  <bpmn:process id="greeting" name="Greeting" isExecutable="true">
    <bpmn:startEvent id="asked" name="Asked">
      <bpmn:outgoing>to-greet</bpmn:outgoing>
    </bpmn:startEvent>
    <bpmn:sequenceFlow id="to-greet" sourceRef="asked" targetRef="greet" />
    <bpmn:serviceTask id="greet" name="Greet">
      <bpmn:extensionElements>
        <zenbpm:taskDefinition type="greet" retries="3" />
        <zenbpm:ioMapping>
          <zenbpm:output source="=greeting" target="greeting" />
        </zenbpm:ioMapping>
      </bpmn:extensionElements>
      <bpmn:incoming>to-greet</bpmn:incoming>
      <bpmn:outgoing>to-greeted</bpmn:outgoing>
    </bpmn:serviceTask>
    <bpmn:sequenceFlow id="to-greeted" sourceRef="greet" targetRef="greeted" />
    <bpmn:endEvent id="greeted" name="Greeted">
      <bpmn:incoming>to-greeted</bpmn:incoming>
    </bpmn:endEvent>
  </bpmn:process>
  <bpmndi:BPMNDiagram id="BPMNDiagram_1">
    <bpmndi:BPMNPlane id="BPMNPlane_1" bpmnElement="greeting">
      <bpmndi:BPMNShape id="asked_di" bpmnElement="asked">
        <dc:Bounds x="160" y="80" width="36" height="36" />
      </bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="greet_di" bpmnElement="greet">
        <dc:Bounds x="256" y="80" width="100" height="80" />
      </bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="greeted_di" bpmnElement="greeted">
        <dc:Bounds x="416" y="80" width="36" height="36" />
      </bpmndi:BPMNShape>
      <bpmndi:BPMNEdge id="to-greet_di" bpmnElement="to-greet">
        <di:waypoint x="196" y="98" />
        <di:waypoint x="226" y="98" />
        <di:waypoint x="226" y="120" />
        <di:waypoint x="256" y="120" />
      </bpmndi:BPMNEdge>
      <bpmndi:BPMNEdge id="to-greeted_di" bpmnElement="to-greeted">
        <di:waypoint x="356" y="120" />
        <di:waypoint x="386" y="120" />
        <di:waypoint x="386" y="98" />
        <di:waypoint x="416" y="98" />
      </bpmndi:BPMNEdge>
    </bpmndi:BPMNPlane>
  </bpmndi:BPMNDiagram>
</bpmn:definitions>
```

`src/main/java/com/example/greeting/GreetingApplication.java`:

```java
package com.example.greeting;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class GreetingApplication {

  public static void main(String[] args) {
    SpringApplication.run(GreetingApplication.class, args);
  }
}
```

`src/main/java/com/example/greeting/GreetingProcess.java`:

```java
package com.example.greeting;

import dev.bpmcrafters.processengineapi.deploy.DeployBundleCommand;
import dev.bpmcrafters.processengineapi.deploy.DeploymentApi;
import dev.bpmcrafters.processengineapi.deploy.NamedResource;
import dev.bpmcrafters.processengineapi.process.StartProcessApi;
import dev.bpmcrafters.processengineapi.process.StartProcessByDefinitionCmd;
import dev.bpmcrafters.processengineapi.springboot.lifecycle.ProcessApplicationInfrastructureReadyEvent;
import dev.bpmcrafters.processengineapi.springboot.lifecycle.ProcessApplicationRunningEvent;
import dev.bpmcrafters.processengineapi.springboot.lifecycle.TaskSubscriptionRegistrationEvent;
import dev.bpmcrafters.processengineapi.task.CompleteTaskCmd;
import dev.bpmcrafters.processengineapi.task.ServiceTaskCompletionApi;
import dev.bpmcrafters.processengineapi.task.SubscribeForTaskCmd;
import dev.bpmcrafters.processengineapi.task.TaskInformation;
import dev.bpmcrafters.processengineapi.task.TaskType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/** Deploys the process, starts it, and does its task. */
@Component
public class GreetingProcess {

  private static final Logger log = LoggerFactory.getLogger(GreetingProcess.class);

  private final DeploymentApi deploymentApi;
  private final StartProcessApi startProcessApi;
  private final ServiceTaskCompletionApi completionApi;

  public GreetingProcess(DeploymentApi deploymentApi, StartProcessApi startProcessApi, ServiceTaskCompletionApi completionApi) {
    this.deploymentApi = deploymentApi;
    this.startProcessApi = startProcessApi;
    this.completionApi = completionApi;
  }

  /** The engine is there from this event on. */
  @EventListener(ProcessApplicationInfrastructureReadyEvent.class)
  public void deploy() {
    deploymentApi.deploy(new DeployBundleCommand(List.of(NamedResource.fromClasspath("greeting.bpmn")), null)).join();
  }

  /** The task is found by its type in the model. */
  @EventListener
  public void subscribe(TaskSubscriptionRegistrationEvent event) {
    event.getTaskSubscriptionApi()
      .subscribeForTask(new SubscribeForTaskCmd(Map.of(), TaskType.EXTERNAL, "greet", null, this::greet, (TaskInformation task) -> {}))
      .join();
  }

  /** Tasks are delivered from this event on. */
  @EventListener(ProcessApplicationRunningEvent.class)
  public void greetKermit() {
    start("Kermit");
  }

  /** Returns the key of the process instance. */
  public String start(String name) {
    String instance = startProcessApi.startProcess(new StartProcessByDefinitionCmd("greeting", Map.of("name", name))).join().getInstanceId();
    log.info("Started the process instance {}", instance);
    return instance;
  }

  private void greet(TaskInformation task, Map<String, ?> variables) {
    String greeting = "Hello " + variables.get("name");
    // Without join() nobody would notice that the engine refused the completion.
    completionApi.completeTask(new CompleteTaskCmd(task.getTaskId(), Map.of("greeting", greeting))).join();
    log.info("{}, says the task {}", greeting, task.getTaskId());
  }
}
```

# Run it

In the folder `greeting`:

```bash
mvn package
java -jar target/greeting-1.0-SNAPSHOT.jar
```

The application waits until the engine is ready, deploys the process and starts it. Among the last lines of its log are these two, with other numbers:

```text
Started the process instance 4754763120437755904
Hello Kermit, says the task 4754763120437755908
```

It goes on running, since more tasks could come. Ask the engine in another terminal what became of the instance, with the number from your log:

```bash
curl http://localhost:8080/v1/process-instances/4754763120437755904
```

The answer has `"state":"completed"`, and the greeting among the `variables`: the process has ended.

Stop the application with Ctrl+C, and the engine with `docker rm --force zenbpm`. The engine forgets everything then.

# What newcomers run into

- **A result does not arrive in the process.** ZenBPM takes from a completion only what an output mapping of the task names. In `greeting.bpmn` that is the line with `zenbpm:output`. Without it the task completes as well, and `greeting` is not among the variables (`ServiceTaskCompletionIT`, [gap 4][gaps]).
- **The first failure of a task stops the process.** A task has one attempt unless the model says `retries`, as `greeting.bpmn` does (`ServiceTaskFailureIT`, [gap 14][gaps]).
- **A completion that failed goes unnoticed.** What the engine refuses is only in the future, so the handler calls `join()` (`ServiceTaskCompletionIT`).
- **`port is already allocated`.** Something else uses 8080 or 9090. Take another number in front of the colon in `docker run`, as in `127.0.0.1:18080:8080`, and the same one in `application.yml`.
- **The application does not start and names `engine.rest-address`.** It has waited a minute for the engine (`StartupCheckIT`). `docker logs zenbpm` says how that is doing. Now and then a new engine gives up with `failed to bootstrap cluster: boot timeout`; `docker start zenbpm` starts it again.

# Where to go from here

- [The testing page](testing-zenbpm.md) tests this process, and this application.
- [The reference page](reference-zenbpm.md) says what each API does on ZenBPM, and [where that differs](reference-zenbpm.md#deviations) from other engines.
- [The example application][example] has a user task, messages and a BPMN error.

[project]: https://github.com/pbinitiative/process-engine-adapters-zenbpm/tree/main/examples/quickstart
[example]: https://github.com/pbinitiative/process-engine-adapters-zenbpm/tree/main/examples
[gaps]: https://github.com/pbinitiative/process-engine-adapters-zenbpm/blob/main/GAPS.md
