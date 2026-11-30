package com.lazerox.jettools;

import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.ConfigurableApplicationContext;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.stream.Collectors;

/** 按源码声明和精确重载签名解析本地 Spring 调用。 */
final class SpringBeanMethods {
    private final ConfigurableApplicationContext context;

    /** 使用发布就绪事件的应用上下文，以便沿用应用的类加载器与 Bean 生命周期。 */
    SpringBeanMethods(ConfigurableApplicationContext context) {
        this.context = context;
    }

    /** 返回可调用的绑定。找不到声明或接收对象时返回空，让客户端继续尝试调试通道。 */
    LocalMethodServer.Binding resolve(String signature) throws ReflectiveOperationException {
        int separator = signature.indexOf('#');
        if (separator <= 0) throw new IllegalArgumentException("方法签名无效");
        Class<?> owner;
        try {
            // 查找声明时不初始化类，只有真正调用静态方法才触发 JVM 的初始化逻辑。
            owner = Class.forName(signature.substring(0, separator), false, context.getClassLoader());
        } catch (ClassNotFoundException missing) {
            return null;
        }
        for (Method method : owner.getDeclaredMethods()) {
            if (method.isSynthetic()) continue;
            String parameters = Arrays.stream(method.getParameterTypes()).map(Class::getTypeName)
                    .collect(Collectors.joining(","));
            if (!signature.substring(separator + 1).equals(method.getName() + "(" + parameters + ")")) continue;
            if (Modifier.isStatic(method.getModifiers())) return binding(method, method, null);
            return resolveBean(owner, method);
        }
        return null;
    }

    /** 兼容接口、父类、工厂方法及代理类型，只在候选唯一时向容器取得业务实例。 */
    private LocalMethodServer.Binding resolveBean(Class<?> owner, Method method) throws IllegalAccessException {
        ConfigurableListableBeanFactory factory = context.getBeanFactory();
        // 利用容器类型元数据发现延迟加载和原型 Bean，避免初始化无关的 FactoryBean。
        LinkedHashSet<String> names = new LinkedHashSet<>(Arrays.asList(factory.getBeanNamesForType(owner, true, false)));
        for (String name : factory.getSingletonNames()) {
            Object bean = factory.getSingleton(name);
            // JDK 代理仅实现接口，按实现类打开调用页时还需查看其固定目标类型。
            if (bean != null && AopUtils.isAopProxy(bean) && owner.isAssignableFrom(AopProxyUtils.ultimateTargetClass(bean))) names.add(name);
        }
        if (names.isEmpty()) return null;
        if (names.size() > 1) throw new IllegalArgumentException("多个 Bean 匹配 " + owner.getName() + "：" + names);
        Object receiver = factory.getBean(names.iterator().next());
        if (Modifier.isPublic(method.getModifiers())) {
            // 代理公开的方法保留事务等拦截器。JDK 代理未暴露的实现类方法需要固定目标。
            Method callable;
            try {
                callable = AopUtils.selectInvocableMethod(method, receiver.getClass());
            } catch (IllegalStateException unexposed) {
                callable = null;
            }
            if (callable != null && !(AopUtils.isCglibProxy(receiver) && Modifier.isFinal(method.getModifiers()))) {
                return binding(method, callable, receiver);
            }
        }
        while (AopUtils.isAopProxy(receiver)) {
            receiver = AopProxyUtils.getSingletonTarget(receiver);
            if (receiver == null) throw new IllegalArgumentException("此方法需要固定的代理目标：" + method);
        }
        return binding(method, method, receiver);
    }

    /** 在执行前检查访问权限，保留源码声明供 Jackson 读取泛型参数。 */
    private LocalMethodServer.Binding binding(Method source, Method callable, Object receiver) throws IllegalAccessException {
        callable.setAccessible(true);
        return new LocalMethodServer.Binding(source, callable, receiver);
    }
}
