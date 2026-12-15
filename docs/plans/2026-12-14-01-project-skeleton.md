# 项目骨架与依赖基线 实现计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**目标：** 建立 `E:\workspace\my\rerag` 下的 Java 多模块工程和 Python 服务骨架，并用测试锁定三个框架的版本与接口。

**架构：** Java 工程分 `rerag-common`、`rerag-service`、`rerag-boot` 三个模块，通过 BOM 锁定 Spring Boot 4.2.0、Spring AI 2.1.0、Spring AI Alibaba Graph 2.1.0.1。Python 侧只有一个带健康检查接口的 FastAPI 服务。本计划只建立骨架，不实现任何业务功能。

**技术栈：** Java 21、Maven 3.6.3、Spring Boot 4.2.0、Spring AI 2.1.0、Spring AI Alibaba Graph 2.1.0.1、JUnit 5、Python 3.10 及以上、uv、FastAPI、pytest。

---

## 执行须知

- **不执行 git 操作。** 提交由项目负责人自行完成。本计划中没有提交步骤。
- **所有命令在 Git Bash 中执行。**
- **Maven 命令统一使用下面的写法**（下文简称“Maven 命令”）。`JAVA_HOME` 必须指向 JDK 21，因为本机默认的 `JAVA_HOME` 是 JDK 17：

```bash
JAVA_HOME=D:/ProgramFile/java/jdk-21.0.9 \
E:/tool/apache-maven-3.6.3-bin/apache-maven-3.6.3/bin/mvn \
  -gs E:/workspace/my/rerag/rerag-app/.mvn/settings-aliyun.xml \
  -s E:/workspace/my/rerag/rerag-app/.mvn/settings-aliyun.xml \
  -Dmaven.repo.local=E:/workspace/my/rerag/.m2/repository \
  -f E:/workspace/my/rerag/rerag-app/pom.xml verify
```

- **uv 命令前加镜像地址**，因为本机不能直接访问 PyPI：

```bash
UV_DEFAULT_INDEX=https://mirrors.aliyun.com/pypi/simple/
```

- **遇到接口与计划中的代码不一致时，停下来报告，不要自行猜测着改。** 本计划中的接口名称已按下列构件核对，但运行结果才是最终依据。

## 已核对的事实（2026-12-14，来源：Maven 中央仓库）

| 事实 | 依据 |
|---|---|
| Spring AI 2.1.0 基于 Spring Boot 4.2.0 构建 | `spring-ai-autoconfigure-model-chat-client` 2.1.0 依赖 `spring-boot-autoconfigure` 4.2.0 |
| Graph 2.1.0.1 依赖的 Spring AI 模块是 2.1.0 | `spring-ai-alibaba-graph-core` 2.1.0.1 的依赖清单 |
| 节点工厂方法是 `AsyncNodeAction.node_async`，条件边工厂方法是 `AsyncEdgeAction.edge_async` | 对 Graph 2.1.0.1 构件执行 `javap` 的结果 |
| `KeyStrategy.REPLACE` 位于包 `com.alibaba.cloud.ai.graph` | 同上 |
| `StateGraph.compile()` 抛出受检异常 `GraphStateException` | 同上 |
| `spring-ai-starter-model-openai` 包含 `ChatClient` 的自动配置 | 该 starter 2.1.0 的依赖清单 |
| Spring Boot 4 的 Web 起步依赖名为 `spring-boot-starter-webmvc` | 该构件 4.2.0 存在 |
| Spring AI 2.1.0 没有重排模型的抽象 | `spring-ai-model` 2.1.0 中没有重排接口 |

---

## 文件结构

| 文件 | 职责 |
|---|---|
| `rerag/.gitignore` | 忽略构建产物和本地环境 |
| `rerag/rerag-app/pom.xml` | 父工程，锁定全部依赖版本 |
| `rerag/rerag-app/rerag-common/pom.xml` | 公共模块，被其他模块依赖 |
| `rerag/rerag-app/rerag-common/src/main/java/com/rerag/common/ReragException.java` | 带错误码的业务异常 |
| `rerag/rerag-app/rerag-service/pom.xml` | 业务模块 |
| `rerag/rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/ChatClientConfig.java` | 创建对话客户端 |
| `rerag/rerag-app/rerag-service/src/test/java/com/rerag/service/reasoning/GraphApiBaselineTest.java` | Graph 接口基线测试 |
| `rerag/rerag-app/rerag-service/src/test/java/com/rerag/service/reasoning/ChatClientConfigTest.java` | 对话客户端配置测试 |
| `rerag/rerag-app/rerag-boot/pom.xml` | 启动模块 |
| `rerag/rerag-app/rerag-boot/src/main/java/com/rerag/boot/ReragApplication.java` | 启动入口 |
| `rerag/rerag-app/rerag-boot/src/main/resources/application.yml` | 配置 |
| `rerag/rerag-app/rerag-boot/src/test/java/com/rerag/boot/ReragApplicationTests.java` | 应用上下文加载测试 |
| `rerag/rerag-parser/pyproject.toml` | Python 服务依赖与工具配置 |
| `rerag/rerag-parser/conftest.py` | 让 pytest 把项目根目录加入模块搜索路径 |
| `rerag/rerag-parser/app/__init__.py` | 包标记 |
| `rerag/rerag-parser/app/main.py` | FastAPI 应用与健康检查接口 |
| `rerag/rerag-parser/tests/test_health.py` | 健康检查测试 |
| `rerag/README.md` | 构建与运行说明 |

`rerag-client` 模块在本计划中不创建。它用于存放对外接口的定义，等第一个对外接口出现时再建立。

---

### 任务 1：父工程与三个模块的依赖配置

**文件：**
- 新建：`rerag/.gitignore`
- 新建：`rerag/rerag-app/pom.xml`
- 新建：`rerag/rerag-app/rerag-common/pom.xml`
- 新建：`rerag/rerag-app/rerag-service/pom.xml`
- 新建：`rerag/rerag-app/rerag-boot/pom.xml`

- [ ] **步骤 1：新建 `rerag/.gitignore`**

```gitignore
target/
.venv/
__pycache__/
*.pyc
.pytest_cache/
.ruff_cache/
node_modules/
dist/
.idea/
.vscode/
.env
```

- [ ] **步骤 2：新建父工程 `rerag/rerag-app/pom.xml`**

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <parent>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-parent</artifactId>
        <version>4.2.0</version>
        <relativePath/>
    </parent>

    <groupId>com.rerag</groupId>
    <artifactId>rerag-parent</artifactId>
    <version>0.1.0-SNAPSHOT</version>
    <packaging>pom</packaging>

    <properties>
        <java.version>21</java.version>
        <spring-ai.version>2.1.0</spring-ai.version>
        <spring-ai-alibaba-graph.version>2.1.0.1</spring-ai-alibaba-graph.version>
    </properties>

    <modules>
        <module>rerag-common</module>
        <module>rerag-service</module>
        <module>rerag-boot</module>
    </modules>

    <dependencyManagement>
        <dependencies>
            <dependency>
                <groupId>org.springframework.ai</groupId>
                <artifactId>spring-ai-bom</artifactId>
                <version>${spring-ai.version}</version>
                <type>pom</type>
                <scope>import</scope>
            </dependency>
            <dependency>
                <groupId>com.alibaba.cloud.ai</groupId>
                <artifactId>spring-ai-alibaba-graph-core</artifactId>
                <version>${spring-ai-alibaba-graph.version}</version>
            </dependency>
            <dependency>
                <groupId>com.rerag</groupId>
                <artifactId>rerag-common</artifactId>
                <version>${project.version}</version>
            </dependency>
            <dependency>
                <groupId>com.rerag</groupId>
                <artifactId>rerag-service</artifactId>
                <version>${project.version}</version>
            </dependency>
        </dependencies>
    </dependencyManagement>
</project>
```

- [ ] **步骤 3：新建 `rerag/rerag-app/rerag-common/pom.xml`**

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <parent>
        <groupId>com.rerag</groupId>
        <artifactId>rerag-parent</artifactId>
        <version>0.1.0-SNAPSHOT</version>
    </parent>

    <artifactId>rerag-common</artifactId>

    <dependencies>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-test</artifactId>
            <scope>test</scope>
        </dependency>
    </dependencies>
</project>
```

- [ ] **步骤 4：新建 `rerag/rerag-app/rerag-service/pom.xml`**

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <parent>
        <groupId>com.rerag</groupId>
        <artifactId>rerag-parent</artifactId>
        <version>0.1.0-SNAPSHOT</version>
    </parent>

    <artifactId>rerag-service</artifactId>

    <dependencies>
        <dependency>
            <groupId>com.rerag</groupId>
            <artifactId>rerag-common</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.ai</groupId>
            <artifactId>spring-ai-starter-model-openai</artifactId>
        </dependency>
        <dependency>
            <groupId>com.alibaba.cloud.ai</groupId>
            <artifactId>spring-ai-alibaba-graph-core</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-test</artifactId>
            <scope>test</scope>
        </dependency>
    </dependencies>
</project>
```

- [ ] **步骤 5：新建 `rerag/rerag-app/rerag-boot/pom.xml`**

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <parent>
        <groupId>com.rerag</groupId>
        <artifactId>rerag-parent</artifactId>
        <version>0.1.0-SNAPSHOT</version>
    </parent>

    <artifactId>rerag-boot</artifactId>

    <dependencies>
        <dependency>
            <groupId>com.rerag</groupId>
            <artifactId>rerag-service</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-webmvc</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-actuator</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-validation</artifactId>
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

- [ ] **步骤 6：运行 Maven 命令，确认依赖可以解析**

运行：Maven 命令（见“执行须知”）。

任务 1 尚无启动类，仅本次验证加 `-Dspring-boot.repackage.skip=true`；任务 5 起执行完整打包。预期为 `BUILD SUCCESS`。项目设置 `rerag-app/.mvn/settings-aliyun.xml` 只包含阿里云公共镜像（`mirrorOf=*`，`https://maven.aliyun.com/repository/public`）。首次构建从该镜像解析依赖和插件，缓存放在项目根目录的 `.m2/repository`；将 `/.m2/` 加入 `.gitignore`。

如果解析失败，报告具体构件坐标和镜像返回的错误，区分构件缺失与网络传输失败。不回退其他仓库，不自行切换依赖版本。

---

### 任务 2：公共模块的业务异常

**文件：**
- 新建：`rerag/rerag-app/rerag-common/src/main/java/com/rerag/common/ReragException.java`
- 测试：`rerag/rerag-app/rerag-common/src/test/java/com/rerag/common/ReragExceptionTest.java`

- [ ] **步骤 1：写失败的测试 `ReragExceptionTest.java`**

```java
package com.rerag.common;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ReragExceptionTest {

    @Test
    void keepsCodeAndMessage() {
        ReragException exception = new ReragException("RAG-0001", "知识空间不存在");

        assertThat(exception.getCode()).isEqualTo("RAG-0001");
        assertThat(exception).hasMessage("知识空间不存在");
    }
}
```

- [ ] **步骤 2：运行测试，确认失败**

运行：Maven 命令加参数 `-pl rerag-common -am`。

预期：编译失败，提示找不到符号 `ReragException`。

- [ ] **步骤 3：新建 `ReragException.java`**

```java
package com.rerag.common;

/**
 * 带错误码的业务异常。错误码用于接口返回和日志检索，消息用于说明原因。
 */
public class ReragException extends RuntimeException {

    private final String code;

    public ReragException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
```

- [ ] **步骤 4：运行测试，确认通过**

运行：Maven 命令加参数 `-pl rerag-common -am`。

预期：`Tests run: 1, Failures: 0`，并以 `BUILD SUCCESS` 结尾。

---

### 任务 3：Graph 接口基线测试

这个测试构造一张包含条件边和循环的最小的图并执行它。它的用途是在升级 Spring AI Alibaba Graph 时发现接口变动，因此会一直保留。

**文件：**
- 测试：`rerag/rerag-app/rerag-service/src/test/java/com/rerag/service/reasoning/GraphApiBaselineTest.java`

- [ ] **步骤 1：新建 `GraphApiBaselineTest.java`**

```java
package com.rerag.service.reasoning;

import static com.alibaba.cloud.ai.graph.StateGraph.END;
import static com.alibaba.cloud.ai.graph.StateGraph.START;
import static com.alibaba.cloud.ai.graph.action.AsyncEdgeAction.edge_async;
import static com.alibaba.cloud.ai.graph.action.AsyncNodeAction.node_async;
import static org.assertj.core.api.Assertions.assertThat;

import com.alibaba.cloud.ai.graph.CompiledGraph;
import com.alibaba.cloud.ai.graph.KeyStrategy;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.RunnableConfig;
import com.alibaba.cloud.ai.graph.StateGraph;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Graph 接口基线测试。用于在升级 Spring AI Alibaba Graph 时发现接口变动。
 */
class GraphApiBaselineTest {

    @Test
    void followsConditionalEdgeUntilConditionIsMet() throws Exception {
        StateGraph graph = new StateGraph("baseline", () -> Map.of("count", KeyStrategy.REPLACE))
                .addNode("increment", node_async(
                        state -> Map.of("count", state.value("count", 0) + 1)))
                .addEdge(START, "increment")
                .addConditionalEdges("increment", edge_async(
                        state -> state.value("count", 0) < 3 ? "again" : "done"),
                        Map.of("again", "increment", "done", END));

        CompiledGraph compiled = graph.compile();
        RunnableConfig config = RunnableConfig.builder().threadId("baseline-1").build();

        Optional<OverAllState> result = compiled.invoke(Map.of("count", 0), config);

        assertThat(result).isPresent();
        assertThat(result.get().value("count", 0)).isEqualTo(3);
    }
}
```

- [ ] **步骤 2：运行测试**

运行：Maven 命令加参数 `-pl rerag-service -am`。

预期：`GraphApiBaselineTest` 通过，`Tests run: 1, Failures: 0`。

如果编译失败并提示 `node_async`、`edge_async` 或 `KeyStrategy.REPLACE` 找不到符号，说明 Graph 的接口与“已核对的事实”不一致。此时停下来报告实际的接口名称。

---

### 任务 4：对话客户端的配置

**文件：**
- 新建：`rerag/rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/ChatClientConfig.java`
- 测试：`rerag/rerag-app/rerag-service/src/test/java/com/rerag/service/reasoning/ChatClientConfigTest.java`

- [ ] **步骤 1：写失败的测试 `ChatClientConfigTest.java`**

测试中用一个模拟的对话模型代替真实模型，因此不需要访问模型网关。

```java
package com.rerag.service.reasoning;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.lenient;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(classes = ChatClientConfig.class,
        properties = "spring.ai.openai.api-key=test-key")
class ChatClientConfigTest {

    @MockitoBean
    private ChatModel chatModel;

    @Autowired
    private ApplicationContext context;

    @BeforeEach
    void provideDefaultOptions() {
        lenient().when(chatModel.getDefaultOptions()).thenReturn(ChatOptions.builder().build());
    }

    @Test
    void createsChatClientFromAutoconfiguredBuilder() {
        assertThat(context.getBean(ChatClient.class)).isNotNull();
    }
}
```

- [ ] **步骤 2：运行测试，确认失败**

运行：Maven 命令加参数 `-pl rerag-service -am`。

预期：编译失败，提示找不到符号 `ChatClientConfig`。

- [ ] **步骤 3：新建 `ChatClientConfig.java`**

```java
package com.rerag.service.reasoning;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 创建对话客户端。对话模型由 Spring AI 根据配置自动装配，这里只负责把它装配成客户端。
 */
@Configuration
public class ChatClientConfig {

    @Bean
    public ChatClient chatClient(ChatClient.Builder builder) {
        return builder.build();
    }
}
```

- [ ] **步骤 4：运行测试，确认通过**

运行：Maven 命令加参数 `-pl rerag-service -am`。

预期：`ChatClientConfigTest` 通过。此时 `GraphApiBaselineTest` 也应继续通过。

---

### 任务 5：启动入口与配置

**文件：**
- 新建：`rerag/rerag-app/rerag-boot/src/main/java/com/rerag/boot/ReragApplication.java`
- 新建：`rerag/rerag-app/rerag-boot/src/main/resources/application.yml`
- 测试：`rerag/rerag-app/rerag-boot/src/test/java/com/rerag/boot/ReragApplicationTests.java`

- [ ] **步骤 1：写失败的测试 `ReragApplicationTests.java`**

```java
package com.rerag.boot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.lenient;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(properties = "spring.ai.openai.api-key=test-key")
class ReragApplicationTests {

    @MockitoBean
    private ChatModel chatModel;

    @Autowired
    private ChatClient chatClient;

    @BeforeEach
    void provideDefaultOptions() {
        lenient().when(chatModel.getDefaultOptions()).thenReturn(ChatOptions.builder().build());
    }

    @Test
    void contextLoadsAndCreatesChatClient() {
        assertThat(chatClient).isNotNull();
    }
}
```

- [ ] **步骤 2：运行测试，确认失败**

运行：Maven 命令（不带 `-pl` 参数，构建全部模块）。

预期：`rerag-boot` 的测试失败，提示找不到启动配置，或找不到 `ChatClient` 对象。

- [ ] **步骤 3：新建 `ReragApplication.java`**

```java
package com.rerag.boot;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(scanBasePackages = "com.rerag")
public class ReragApplication {

    public static void main(String[] args) {
        SpringApplication.run(ReragApplication.class, args);
    }
}
```

- [ ] **步骤 4：新建 `application.yml`**

模型网关的地址、密钥和模型名称都通过环境变量注入，不写入代码仓库。

```yaml
spring:
  application:
    name: rerag-app
  ai:
    openai:
      api-key: ${RERAG_LLM_API_KEY:}
      base-url: ${RERAG_LLM_BASE_URL:}
      chat:
        options:
          model: ${RERAG_LLM_CHAT_MODEL:}
          temperature: 0.1
      embedding:
        options:
          model: ${RERAG_LLM_EMBEDDING_MODEL:}

server:
  port: 8080

management:
  endpoints:
    web:
      exposure:
        include: health,info
```

- [ ] **步骤 5：运行全部模块的测试**

运行：Maven 命令（不带 `-pl` 参数）。

预期：三个模块的测试全部通过，共 4 个测试（`ReragExceptionTest` 1 个，`rerag-service` 2 个，`ReragApplicationTests` 1 个），并以 `BUILD SUCCESS` 结尾。

- [ ] **步骤 6：启动应用并访问健康检查**

运行下面的命令启动应用，它在后台持续运行：

```bash
JAVA_HOME=D:/ProgramFile/java/jdk-21.0.9 \
E:/tool/apache-maven-3.6.3-bin/apache-maven-3.6.3/bin/mvn \
  -gs E:/workspace/my/rerag/rerag-app/.mvn/settings-aliyun.xml \
  -s E:/workspace/my/rerag/rerag-app/.mvn/settings-aliyun.xml \
  -Dmaven.repo.local=E:/workspace/my/rerag/.m2/repository \
  -f E:/workspace/my/rerag/rerag-app/pom.xml \
  -pl rerag-boot spring-boot:run
```

应用启动后，在另一个终端执行：

```bash
curl -s http://localhost:8080/actuator/health
```

预期：返回 `{"status":"UP"}`。然后停止刚才启动的应用。

---

### 任务 6：Python 解析服务骨架

**文件：**
- 新建：`rerag/rerag-parser/pyproject.toml`
- 新建：`rerag/rerag-parser/conftest.py`
- 新建：`rerag/rerag-parser/app/__init__.py`
- 新建：`rerag/rerag-parser/app/main.py`
- 测试：`rerag/rerag-parser/tests/test_health.py`

- [ ] **步骤 1：新建 `pyproject.toml`**

```toml
[project]
name = "rerag-parser"
version = "0.1.0"
description = "ReRAG 文档解析与切分服务"
requires-python = ">=3.10"
dependencies = [
    "fastapi>=0.115,<1",
    "uvicorn>=0.30,<1",
]

[dependency-groups]
dev = [
    "pytest>=8,<9",
    "httpx>=0.27,<1",
    "ruff>=0.6,<1",
]

[tool.uv]
package = false

[tool.pytest.ini_options]
testpaths = ["tests"]

[tool.ruff]
line-length = 100
target-version = "py310"
```

- [ ] **步骤 2：新建 `conftest.py`**

文件放在 `rerag/rerag-parser` 目录下，内容只有下面一行注释。它的作用是让 pytest 把项目根目录加入模块搜索路径。

```python
# 根目录下的 conftest.py 使 pytest 把本目录加入模块搜索路径，测试中因此可以导入 app 包。
```

- [ ] **步骤 3：新建 `app/__init__.py`**

空文件。

- [ ] **步骤 4：写失败的测试 `tests/test_health.py`**

```python
from fastapi.testclient import TestClient

from app.main import app


def test_health_returns_ok():
    response = TestClient(app).get("/health")

    assert response.status_code == 200
    assert response.json() == {"status": "ok"}
```

- [ ] **步骤 5：安装依赖**

```bash
cd E:/workspace/my/rerag/rerag-parser && UV_DEFAULT_INDEX=https://mirrors.aliyun.com/pypi/simple/ uv sync
```

预期：输出中包含 `Installed` 字样，并生成 `.venv` 目录。如果 `uv` 提示找不到符合要求的 Python 版本，报告 `python --version` 的输出。

- [ ] **步骤 6：运行测试，确认失败**

```bash
cd E:/workspace/my/rerag/rerag-parser && uv run pytest
```

预期：失败，提示 `ModuleNotFoundError: No module named 'app.main'`。

- [ ] **步骤 7：新建 `app/main.py`**

```python
from fastapi import FastAPI

app = FastAPI(title="rerag-parser")


@app.get("/health")
def health() -> dict[str, str]:
    return {"status": "ok"}
```

- [ ] **步骤 8：运行测试和代码检查，确认通过**

```bash
cd E:/workspace/my/rerag/rerag-parser && uv run pytest && uv run ruff check app tests
```

预期：`1 passed`，随后 `ruff` 输出 `All checks passed!`。

---

### 任务 7：编写项目说明

**文件：**
- 新建：`rerag/README.md`

- [ ] **步骤 1：新建 `rerag/README.md`**

````markdown
# ReRAG

面向电信业务客服问答的推理/反思式检索增强生成系统。总体设计见 `docs/ReRAG-总体设计.md`。

## 目录

| 目录 | 内容 |
|---|---|
| `rerag-app` | Java 工程，包含 `rerag-common`、`rerag-service`、`rerag-boot` 三个模块 |
| `rerag-parser` | Python 文档解析与切分服务 |
| `docs` | 设计文档与实现计划 |

## 环境要求

- JDK 21
- Maven 3.6.3 及以上
- Python 3.10 及以上，uv
- 可以访问阿里云 Maven 公共镜像（项目依赖和构建插件只从该镜像解析）
## 构建并运行测试

下面的命令在本机（Windows，Git Bash）可以直接执行。其他环境请替换 JDK、Maven 和 Maven 配置文件的路径。

```bash
JAVA_HOME=D:/ProgramFile/java/jdk-21.0.9 \
E:/tool/apache-maven-3.6.3-bin/apache-maven-3.6.3/bin/mvn \
  -gs E:/workspace/my/rerag/rerag-app/.mvn/settings-aliyun.xml \
  -s E:/workspace/my/rerag/rerag-app/.mvn/settings-aliyun.xml \
  -Dmaven.repo.local=E:/workspace/my/rerag/.m2/repository \
  -f rerag-app/pom.xml verify
```

## 运行 Java 服务

需要先设置以下环境变量，它们指向公司模型网关：

| 环境变量 | 含义 |
|---|---|
| `RERAG_LLM_API_KEY` | 模型网关的密钥 |
| `RERAG_LLM_BASE_URL` | 模型网关的地址 |
| `RERAG_LLM_CHAT_MODEL` | 对话模型的名称 |
| `RERAG_LLM_EMBEDDING_MODEL` | 向量化模型的名称 |

```bash
JAVA_HOME=D:/ProgramFile/java/jdk-21.0.9 \
E:/tool/apache-maven-3.6.3-bin/apache-maven-3.6.3/bin/mvn \
  -gs E:/workspace/my/rerag/rerag-app/.mvn/settings-aliyun.xml \
  -s E:/workspace/my/rerag/rerag-app/.mvn/settings-aliyun.xml \
  -Dmaven.repo.local=E:/workspace/my/rerag/.m2/repository \
  -f rerag-app/pom.xml -pl rerag-boot spring-boot:run
```

服务启动后访问 `http://localhost:8080/actuator/health` 检查状态。

## 运行 Python 服务

本机不能直接访问 PyPI，需要指定镜像。

```bash
cd rerag-parser
UV_DEFAULT_INDEX=https://mirrors.aliyun.com/pypi/simple/ uv sync
uv run uvicorn app.main:app --port 8081
```

服务启动后访问 `http://localhost:8081/health` 检查状态。
````

- [ ] **步骤 2：按说明实际操作一遍**

按 `README.md` 中的命令运行 Java 测试、Python 测试，确认命令和预期结果一致。不一致时修改 `README.md`，使它与实际操作一致。

---

## 完成标准

- Maven 命令（不带 `-pl` 参数）以 `BUILD SUCCESS` 结尾，4 个 Java 测试全部通过
- `uv run pytest` 输出 `1 passed`，`uv run ruff check app tests` 输出 `All checks passed!`
- Java 服务启动后，`/actuator/health` 返回 `{"status":"UP"}`
- `README.md` 中的命令都实际执行过

## 本计划不包含的内容

以下内容在后续计划中实现，每份计划对应一个可以独立验证的增量：

| 计划 | 内容 |
|---|---|
| 02 接入管线 | 文档解析、切分、向量化、写入索引；基础环境的 docker-compose |
| 03 检索 | 索引字段、混合检索、权限与时效过滤、重排客户端 |
| 04 推理图 | 八个节点的实现、路由器、提示词、状态字段 |
| 05 问答接口 | 流式问答接口、会话、引用预览 |
| 06 缓存与轨迹 | 常见问题缓存、轨迹记录、调试页面 |
