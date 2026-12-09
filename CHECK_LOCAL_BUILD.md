# 本地构建说明

## 快速验证（仅确认带 gradle-wrapper.jar 的项目可执行，不进行完整构建）

```bash
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
export PATH="$JAVA_HOME/bin:$PATH"
cd /path/to/SuperUser
chmod +x gradlew
./gradlew tasks
```

预期输出包含 'assembleDebug' 和 'assembleRelease'。

## 完整构建（可选）

```bash
./gradlew assembleDebug
./gradlew assembleRelease
```

产物路径：
- Debug: app/build/outputs/apk/debug/app-debug.apk
- Release: app/build/outputs/apk/release/app-release-unsigned.apk

## 注意事项

- 完整构建可能需要解压 gradle-wrapper.jar 并下载部分依赖
- 仅用于本地验证是否“能做到”；CI 会接管完整流程