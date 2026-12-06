# 依赖漏洞修复计划

## 现状

CI 中的 Trivy 扫描（`--severity HIGH,CRITICAL --ignore-unfixed`）发现以下主要风险：

| 组件 | 当前版本 | 风险 | 建议 |
|---|---|---|---|
| org.springframework:spring-webmvc | 6.1.1（随 Spring Boot 3.2.0） | CRITICAL：CVE-2026-47884（XsltView 路径限制不当导致 RCE） | 升级 Spring Boot 到包含修复的版本 |
| org.springframework:spring-webmvc | 6.1.1 | HIGH：CVE-2024-38816 / CVE-2024-38819（路径穿越） | 升级到 6.1.13+ |
| org.springframework:spring-web | 6.1.1 | HIGH：CVE-2026-41842（静态资源解析 DoS）、CVE-2026-41845（XSS） | 升级到修复版本 |
| org.xerial.snappy:snappy-java | 1.1.10.5 | HIGH：解压时无界内存分配 DoS、畸形输入缓冲区溢出 | 升级到 1.1.10.9+ |

> 完整报告见 CI 运行产物 `trivy-report`，或本地执行：
>
> ```powershell
> trivy fs --scanners vuln --severity HIGH,CRITICAL --ignore-unfixed .
> ```

## 处理策略

当前 CI 处于**审计模式**（`--exit-code 0`）：扫描结果上传为 artifact，但不阻断构建。原因是漏洞位于 Spring Boot 3.2.0 的传递依赖中，直接阻断会让所有提交变红，失去 CI 的可用性。

升级完成后再把 CI 切回**阻断模式**：

```yaml
trivy fs --scanners vuln --severity HIGH,CRITICAL --ignore-unfixed --exit-code 1 .
```

## 升级步骤

1. 将父 POM 的 Spring Boot 版本从 `3.2.0` 升级到当前 3.2.x 的最新补丁版本，验证 `mvn verify`。
2. 如果 3.2.x 仍包含上述 CVE，评估升级到 3.3.x / 3.4.x：
   - 重点检查 MyBatis-Plus 3.5.5 与 Spring Boot 3.4 的兼容性，必要时升级 MyBatis-Plus。
   - 检查 Knife4j 4.5.0 是否兼容 Spring Boot 3.4。
   - 检查 `spring-boot-starter-parent` 升级后 Jakarta/Jackson 的行为变化。
3. 在父 POM 的 `dependencyManagement` 中显式管理 `snappy-java` 版本，覆盖传递依赖。
4. 重新执行：
   ```powershell
   cd microservices
   mvn -B clean verify
   trivy fs --scanners vuln --severity HIGH,CRITICAL --ignore-unfixed .
   ```
5. 确认 HIGH/CRITICAL 清零后，把 CI 切回阻断模式。

## 验收标准

- `mvn -B verify` 全部通过（含 Testcontainers 集成测试）
- 前端 `npm run build` 通过
- Trivy 扫描无 HIGH / CRITICAL（或所有残留项都在 `.trivyignore` 中逐条说明理由）
- CI 的 security job 使用 `--exit-code 1`
