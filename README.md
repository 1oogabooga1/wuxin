<h1 align="center">
  <img src="docs/wuxin.svg" width="100%" alt="Wuxin 五芯 — Five cores. Five hearts. Five innovations.">
</h1>
<p align="center">
  <a href="https://github.com/1oogabooga1/wuxin/actions/workflows/maven.yml">
    <img alt="Java CI" src="https://github.com/1oogabooga1/wuxin/actions/workflows/maven.yml/badge.svg?branch=main&amp;event=push">
  </a>
  <a href="LICENSE">
    <img alt="License MIT" src="https://img.shields.io/badge/License-MIT-286B68">
  </a>
  <img alt="Java 21" src="https://img.shields.io/badge/Java-21-184C50">
</p>
<p align="center">
  <strong>Can one small test case help a student find a bug in C without giving away the fix?</strong>
</p>

<p align="center">
  <a href="#why-wuxin">Our name</a> &nbsp;·&nbsp;
  <a href="#two-programs-one-score">Example</a> &nbsp;·&nbsp;
  <a href="#how-hint-verification-would-work">Design</a> &nbsp;·&nbsp;
  <a href="#getting-started">Getting started</a> &nbsp;·&nbsp;
  <a href="#roadmap">Roadmap</a> &nbsp;·&nbsp;
  <a href="#meet-the-team">Team</a>
</p>

We're five students at **Beijing Institute of Technology**. **Wuxin 五芯** is our research project on AI tutoring for beginners in C. We want to give learners a test case small enough to trace by hand and leave them the pleasure of finding the bug.

## Why Wuxin

The **五** in *Wǔxīn* means “five.” Look closely at **芯** and you can see **心**, a heart, tucked beneath the top strokes. Say *xīn* aloud and you can also hear **新**, meaning “new.”

| 五芯 · Five cores | 五心 · Five hearts | 五新 · Five innovations |
|:---|:---|:---|
| The tutor, the models, the course data, the C checker and the interface form the five foundations of Wuxin. | All five of us want to leave one moment to the learner — the moment they say, “I see where I went wrong.” | We each bring one idea to the project. Our [five research questions](#meet-the-team) are how we plan to put those ideas to the test. |

## Two programs, one score

Two functions try to find the largest number in an array. On the same ten tests, both score **7/10**. A different input reveals each bug.

| Test input | Expected maximum | Program A | Program B |
|:---|---:|---:|---:|
| `[-8, -3, -5]` | `-3` | **`0` ✗** | `-3` ✓ |
| `[2, 4, 9]` | `9` | `9` ✓ | **`4` ✗** |

> **Hint for A** · Trace `[-8, -3, -5]`. What value does the running maximum hold before and after each comparison?
>
> **Hint for B** · Trace `[2, 4, 9]`. Which array indices does the loop actually visit?

We wrote these hints by hand. In the experiment, we will measure how often a model finds a test that **fails on the target program and passes on the other**.

## How hint verification would work

```mermaid
flowchart TD
    A["Read permitted task details and student code"] --> B["Propose a small test input"]
    B --> C["Run the program in isolation"]
    C --> D{"Does the output differ from the reference?"}
    D -->|Yes| E["Apply the hint policy and show allowed details"]
    D -->|No or inconclusive| F["Withhold this input"]
```

Instructors could disable hints, allow only the test input, or allow an accompanying question. The first experiments will use exercises and programs written by the team. Live Lexue access requires university approval. Hidden tests and submission actions are outside the scope of the project.

## Getting started

![Java 21](https://img.shields.io/badge/Java-21-184C50?style=flat-square)
![Maven 3.10.3](https://img.shields.io/badge/Maven-3.10.3-286B68?style=flat-square)
![Spring Boot 4.2.1](https://img.shields.io/badge/Spring_Boot-4.2.1-388478?style=flat-square)
![Spring AI 2.1.1](https://img.shields.io/badge/Spring_AI-2.1.1-9C4938?style=flat-square)

**Current status** · The [Spring Boot and Spring AI demo](mcp-server/README.md) reads a synthetic exercise, student code and visible feedback without a BIT login. Hint generation is still planned.

| Module | Responsibility |
|:---|:---|
| [`agent-service`](agent-service/README.md) | Expose [CourseContext](agent-service/src/main/java/dev/wuxin/agent/course/CourseContext.java) through a request-scoped MCP adapter and call [DeepSeek](agent-service/README.md#call-a-model). Tutor orchestration and hint policy are planned. |
| [`mcp-server`](mcp-server/README.md) | Provide read-only access to permitted course context through the Model Context Protocol (MCP). |
| [`sandbox`](sandbox/README.md) | Run one synthetic `array-max` function on one input. Compare the Python and Bubblewrap baseline with a Spring Boot service that uses NsJail and checks the result in Java. Agent integration is planned. |

From the repository root, use **JDK 21** and the included [Maven Wrapper](.mvn/wrapper/maven-wrapper.properties). The first run may need internet access to download Maven.

```sh
./mvnw -v
./mvnw clean verify
```

In PowerShell, use `.\mvnw.cmd` in place of `./mvnw`. The tests start local MCP processes. The [PostgreSQL tests](mcp-server/README.md#testing) require a disposable database or an opt-in Testcontainers run. The [Linux sandbox tests and benchmark](sandbox/README.md#test-the-java-runner) are opt-in.

Open a fresh [course client](mcp-server/README.md#agent-integration) for each hint, even for the same student and exercise. The first code or feedback read selects one submission for that request. Each read checks access again. The demo has no login, hint generator or live Lexue connection.

## Roadmap

- [x] Set up the [multi-module Maven build](pom.xml) and wrapper.
- [x] Read a task, a student attempt and visible feedback through [MCP](mcp-server/README.md).
- [ ] Add the paired C programs and their ten test cases so anyone can reproduce the example.
- [ ] Generate a hint for one exercise using local course data.
- [ ] Check the proposed input in an isolated environment before showing it.
- [ ] Compare upfront context with on-demand MCP tools, each with verification enabled and disabled.

## Meet the team

We each lead one part of Wuxin and share responsibility for the experiment.

| Core | Name | Role | Research question |
|:---:|:---|:---|:---|
| 一 | Dmitrii Dobrydin<br>[@1oogabooga1](https://github.com/1oogabooga1) | **Tech Lead & Backend Integration** | How can the tutor respect an instructor's hint policy at every step? |
| 二 | Nihat Mursalli<br>[@NihatMursalli](https://github.com/NihatMursalli) | **Model Integration** | Can a model find a single input that distinguishes two bugs with the same score? |
| 三 | Kamran Abdullayev<br>[@Voryalis](https://github.com/Voryalis) | **MCP & Course Data** | How little course information does the tutor need to give a useful hint? |
| 四 | Aydana Dzhamalkhanova | **Test & Verification Engineer** | How can we check that a proposed input really exposes the bug before a learner sees it? |
| 五 | Ardak Shakmanova<br>[@ardyxxie](https://github.com/ardyxxie) | **Frontend & End-to-End Testing** | When does a short guiding question help more than a test input alone? |
