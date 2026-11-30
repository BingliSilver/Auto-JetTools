package com.lazerox.jettools;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.ContextClosedEvent;

import java.io.IOException;

/** 跟随本地 Spring Boot 应用生命周期开放及关闭开发调用通道。 */
public final class BootInvocationListener implements ApplicationListener<ApplicationEvent> {
    private ConfigurableApplicationContext owner;
    private LocalMethodServer server;

    /** 等业务单例就绪再发布连接信息，关闭相同上下文时释放端口。 */
    @Override
    public synchronized void onApplicationEvent(ApplicationEvent event) {
        if (!Boolean.getBoolean("auto.jettools.local.spring")) return;
        try {
            if (event instanceof ApplicationReadyEvent ready && server == null) {
                ConfigurableApplicationContext context = ready.getApplicationContext();
                if (context.getParent() != null) return;
                ObjectMapper mapper = context.getBeanProvider(ObjectMapper.class).getIfUnique();
                if (mapper == null) mapper = new ObjectMapper().findAndRegisterModules();
                server = new LocalMethodServer(mapper).startSpring(new SpringBeanMethods(context));
                owner = context;
            } else if (event instanceof ContextClosedEvent closed && closed.getApplicationContext() == owner && server != null) {
                server.close();
                server = null;
                owner = null;
            }
        } catch (IOException failure) {
            // 本地工具端口不可用时，业务应用仍应完成启动。
            System.err.println("Auto-JetTools 本地调用通道不可用：" + failure.getMessage());
        }
    }
}
