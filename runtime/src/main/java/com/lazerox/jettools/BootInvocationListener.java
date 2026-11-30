package com.lazerox.jettools;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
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
            if (event instanceof ApplicationReadyEvent && server == null) {
                ConfigurableApplicationContext context = ((ApplicationReadyEvent) event).getApplicationContext();
                if (context.getParent() != null) return;
                ObjectMapper mapper;
                try {
                    // 按类型查找会沿用应用的主 ObjectMapper，兼容 Spring 5.0 的容器接口。
                    mapper = context.getBean(ObjectMapper.class);
                } catch (NoSuchBeanDefinitionException unavailable) {
                    // 应用未配置映射器或多个候选没有主实例时，使用本地调用专用映射器。
                    mapper = new ObjectMapper().findAndRegisterModules();
                }
                server = new LocalMethodServer(mapper).startSpring(new SpringBeanMethods(context));
                owner = context;
            } else if (event instanceof ContextClosedEvent && ((ContextClosedEvent) event).getApplicationContext() == owner && server != null) {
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
