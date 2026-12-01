package com.lazerox.jettools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.lang.management.RuntimeMXBean;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Base64;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/** 应用主动登记的本地开发调用入口，生命周期由应用或 Spring 容器管理。 */
public final class LocalMethodServer implements AutoCloseable {
    private static final int MAX_BYTES = 1024 * 1024;
    private final ObjectMapper mapper;
    private final Map<String, Binding> methods = new HashMap<>();
    private final String token;
    private HttpServer server;
    private Path descriptor;
    private SpringBeanMethods springMethods;

    /** 使用应用的 Jackson 配置，使时间、泛型 DTO 和自定义字段转换与业务保持一致。 */
    public LocalMethodServer(ObjectMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper);
        byte[] secret = new byte[32];
        new SecureRandom().nextBytes(secret);
        token = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
    }

    /**
     * 登记源码中的公开方法及其实际调用对象。静态方法的 receiver 传 null。
     * Spring 接口代理可使用实现类作为 declaration，receiver 传容器取得的代理。
     */
    public synchronized LocalMethodServer register(Class<?> declaration, Object receiver, String name,
                                                   Class<?>... parameterTypes) throws NoSuchMethodException {
        if (server != null) throw new IllegalStateException("请在启动前登记方法");
        Method source = declaration.getMethod(name, parameterTypes);
        Method callable = source;
        if (!Modifier.isStatic(source.getModifiers())) {
            Objects.requireNonNull(receiver, "实例方法需要实际业务对象");
            // JDK 动态代理通过公开接口调用，CGLIB 和普通实例通过原声明调用。
            if (!source.getDeclaringClass().isInstance(receiver)) {
                callable = Arrays.stream(receiver.getClass().getInterfaces())
                        .filter(api -> api.isAssignableFrom(declaration))
                        .map(api -> interfaceMethod(api, name, parameterTypes))
                        .filter(Objects::nonNull).findFirst().orElseThrow(
                                () -> new NoSuchMethodException("代理没有公开此方法：" + source));
            }
        } else if (receiver != null) {
            throw new IllegalArgumentException("静态方法请传入 null 实例");
        }
        String types = Arrays.stream(parameterTypes).map(Class::getTypeName).collect(Collectors.joining(","));
        String key = declaration.getName() + "#" + name + "(" + types + ")";
        if (methods.putIfAbsent(key, new Binding(source, callable, receiver)) != null) {
            throw new IllegalArgumentException("重复登记方法：" + key);
        }
        return this;
    }

    /** 在代理接口上定位相同参数类型的重载。 */
    private static Method interfaceMethod(Class<?> api, String name, Class<?>[] parameters) {
        try {
            return api.getMethod(name, parameters);
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    /** 启动回环监听，并在用户目录原子发布本进程的连接信息。 */
    public synchronized LocalMethodServer start() throws IOException {
        if (server != null || (methods.isEmpty() && springMethods == null)) throw new IllegalStateException("请先登记方法，每个组件只启动一次");
        Path dir = Files.createDirectories(Paths.get(System.getProperty("user.home"), ".auto-jettools", "sessions"));
        // Java 8 的 HotSpot/OpenJDK 以 PID@主机名标识 JVM，IDEA 按相同 PID 发现会话。
        RuntimeMXBean runtime = ManagementFactory.getRuntimeMXBean();
        String pidText = runtime.getName().split("@", 2)[0];
        if (!pidText.matches("[0-9]+")) throw new IOException("无法识别当前 JVM 的进程号");
        long pid = Long.parseLong(pidText);
        Path destination = dir.resolve(pid + (springMethods == null ? ".json" : ".spring.json"));
        Path temp = Files.createTempFile(dir, "session-", ".tmp");
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/invoke", this::handle);
            server.start();
            ObjectNode info = mapper.createObjectNode();
            info.put("port", server.getAddress().getPort()).put("token", token);
            info.put("jvmStarted", runtime.getStartTime());
            mapper.writeValue(temp.toFile(), info);
            Files.move(temp, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            descriptor = destination;
            return this;
        } catch (IOException | RuntimeException failure) {
            close();
            throw failure;
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /** 校验本进程的调用凭据，再按会话类型解析手动登记的方法或 Spring Bean 方法。 */
    private void handle(HttpExchange exchange) throws IOException {
        try {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            if (!"POST".equals(exchange.getRequestMethod()) || !"/invoke".equals(exchange.getRequestURI().getPath()) ||
                    auth == null || !MessageDigest.isEqual(auth.getBytes(StandardCharsets.UTF_8),
                    ("Bearer " + token).getBytes(StandardCharsets.UTF_8))) {
                exchange.sendResponseHeaders(403, -1);
                return;
            }
            byte[] body = readRequest(exchange.getRequestBody());
            ObjectNode reply = mapper.createObjectNode();
            try {
                if (body.length > MAX_BYTES) throw new IllegalArgumentException("参数超过 1 MiB");
                JsonNode request = mapper.readTree(body);
                String signature = request.path("method").asText();
                Binding binding = springMethods == null ? methods.get(signature) : springMethods.resolve(signature);
                if (binding == null) {
                    // 签名查找失败发生在执行之前，只有此时才允许客户端尝试其他通道。
                    reply.put("unresolved", true);
                    throw new IllegalArgumentException("当前服务未找到可调用的方法：" + signature);
                }
                JsonNode values = request.path("arguments");
                Method source = binding.source;
                if (!values.isArray() || values.size() != source.getParameterCount()) {
                    throw new IllegalArgumentException("参数数量与服务中的方法签名不一致");
                }
                Object[] args = new Object[values.size()];
                for (int i = 0; i < args.length; i++) {
                    // 以服务的真实泛型声明转换，避免 List<DTO> 中的元素被映射成 Map。
                    if (values.get(i).isNull() && source.getParameterTypes()[i].isPrimitive()) {
                        throw new IllegalArgumentException("基本类型参数不能传 null");
                    }
                    args[i] = mapper.convertValue(values.get(i), mapper.constructType(source.getGenericParameterTypes()[i]));
                }
                Object value = binding.callable.invoke(binding.receiver, args);
                reply.set("value", mapper.valueToTree(value));
            } catch (SpringBeanMethods.Unresolved missing) {
                // 单独标记查找失败；业务异常仍走原错误分支，避免重复执行业务方法。
                reply.put("unresolved", true);
                reply.put("error", missing.getMessage());
            } catch (Exception failure) {
                Throwable cause = failure instanceof InvocationTargetException ? failure.getCause() : failure;
                reply.put("error", cause.toString());
            }
            byte[] response = mapper.writeValueAsBytes(reply);
            if (response.length > MAX_BYTES) {
                response = mapper.writeValueAsBytes(mapper.createObjectNode().put("error", "调用已完成，返回值超过 1 MiB"));
            }
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
        } finally {
            exchange.close();
        }
    }

    /** 最多读取上限加一个字节，以区分刚好满额与超限请求。 */
    private static byte[] readRequest(InputStream input) throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        while (body.size() <= MAX_BYTES) {
            int count = input.read(buffer, 0, Math.min(buffer.length, MAX_BYTES + 1 - body.size()));
            if (count < 0) break;
            body.write(buffer, 0, count);
        }
        return body.toByteArray();
    }

    /** 服务停止时释放监听端口，并移除 IDEA 用于发现本次运行的连接信息。 */
    @Override
    public synchronized void close() throws IOException {
        if (server != null) server.stop(0);
        server = null;
        if (descriptor != null) Files.deleteIfExists(descriptor);
        descriptor = null;
    }

    /** 分别保存泛型参数所在的源码方法与代理上实际可执行的方法。 */
    static final class Binding {
        final Method source;
        final Method callable;
        final Object receiver;

        /** 同时保留泛型参数声明与调用目标，使代理方法也能使用业务类型转换参数。 */
        Binding(Method source, Method callable, Object receiver) {
            this.source = source;
            this.callable = callable;
            this.receiver = receiver;
        }
    }

    /** 由本地启动扩展创建独立会话，避免覆盖应用主动登记的调用入口。 */
    LocalMethodServer startSpring(SpringBeanMethods resolver) throws IOException {
        springMethods = resolver;
        return start();
    }
}
