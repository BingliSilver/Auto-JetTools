package com.lazerox.jettools;

import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.stereotype.Service;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.stream.Collectors;

/** 只在已实例化的业务 Service 中按精确源码签名查找方法。 */
final class SpringBeanMethods {
    private final ConfigurableApplicationContext context;

    /** 使用产生就绪事件的容器，确保取得本次应用运行中的业务实例。 */
    SpringBeanMethods(ConfigurableApplicationContext context) {
        this.context = context;
    }

    /** 从实际单例类型中解析签名，不根据请求中的类名加载类或创建对象。 */
    LocalMethodServer.Binding resolve(String signature) throws ReflectiveOperationException {
        int separator = signature.indexOf('#');
        if (separator <= 0) throw new IllegalArgumentException("方法签名无效");
        String owner = signature.substring(0, separator);
        LocalMethodServer.Binding match = null;
        for (String name : context.getBeanFactory().getSingletonNames()) {
            Object bean = context.getBeanFactory().getSingleton(name);
            if (bean == null) continue;
            Class<?> type = AopProxyUtils.ultimateTargetClass(bean);
            if (!owner.equals(type.getName()) || !AnnotatedElementUtils.hasAnnotation(type, Service.class)) continue;
            for (Method method : type.getDeclaredMethods()) {
                if (method.isSynthetic() || Modifier.isStatic(method.getModifiers())) continue;
                String parameters = Arrays.stream(method.getParameterTypes()).map(Class::getTypeName)
                        .collect(Collectors.joining(","));
                if (!signature.equals(owner + "#" + method.getName() + "(" + parameters + ")")) continue;
                if (match != null) throw new IllegalArgumentException("存在多个匹配的 Service 实例：" + owner);
                Object receiver = bean;
                Method callable = method;
                if (Modifier.isPublic(method.getModifiers())) {
                    // 公开方法沿用代理，以便应用事务等拦截器正常生效。
                    callable = AopUtils.selectInvocableMethod(method, bean.getClass());
                } else {
                    // 私有方法应作用于已注入依赖的目标对象，不能在空的 CGLIB 代理壳上执行。
                    while (AopUtils.isAopProxy(receiver)) {
                        receiver = AopProxyUtils.getSingletonTarget(receiver);
                        if (receiver == null) throw new IllegalArgumentException("此服务代理没有固定单例目标");
                    }
                }
                if (!callable.trySetAccessible()) throw new IllegalAccessException("无法访问方法：" + signature);
                match = new LocalMethodServer.Binding(method, callable, receiver);
            }
        }
        if (match == null) throw new NoSuchMethodException("未找到已实例化的 @Service 方法：" + signature);
        return match;
    }
}
