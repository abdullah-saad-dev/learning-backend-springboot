package com.example.demo.config;

import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.aop.interceptor.AsyncUncaughtExceptionHandler;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.TaskDecorator;
import org.springframework.scheduling.annotation.AsyncConfigurer;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/**
 * Configures a bounded {@link ThreadPoolTaskExecutor} for outbound email delivery and as the
 * default {@code @Async} executor, with MDC propagation and graceful shutdown.
 */
@Slf4j
@Configuration
public class AsyncConfig implements AsyncConfigurer {

    @Value("${app.async.email.core-pool-size:2}")
    private int corePoolSize = 2;

    @Value("${app.async.email.max-pool-size:4}")
    private int maxPoolSize = 4;

    @Value("${app.async.email.queue-capacity:100}")
    private int queueCapacity = 100;

    @Value("${app.async.email.await-termination-seconds:30}")
    private int awaitTerminationSeconds = 30;

    private ThreadPoolTaskExecutor emailExecutorInstance;

    @Bean(name = "emailTaskExecutor")
    public ThreadPoolTaskExecutor emailTaskExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(Math.max(corePoolSize, 1));
        executor.setMaxPoolSize(Math.max(maxPoolSize, Math.max(corePoolSize, 1)));
        executor.setQueueCapacity(Math.max(queueCapacity, 0));
        executor.setThreadNamePrefix("email-worker-");
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(Math.max(awaitTerminationSeconds, 1));
        executor.setTaskDecorator(mdcTaskDecorator());
        executor.setRejectedExecutionHandler((runnable, pool) -> {
            log.atError()
                    .setMessage("email worker pool rejected task because capacity is exhausted")
                    .addKeyValue("activeCount", pool.getActiveCount())
                    .addKeyValue("poolSize", pool.getPoolSize())
                    .addKeyValue("queueSize", pool.getQueue().size())
                    .log();
            throw new RejectedExecutionException("emailTaskExecutor queue is full");
        });
        executor.initialize();
        this.emailExecutorInstance = executor;
        return executor;
    }

    @Override
    public Executor getAsyncExecutor() {
        return emailExecutorInstance != null ? emailExecutorInstance : emailTaskExecutor();
    }

    @Override
    public AsyncUncaughtExceptionHandler getAsyncUncaughtExceptionHandler() {
        return (ex, method, params) -> log.atError()
                .setMessage("uncaught exception in async method")
                .addKeyValue("method", method.getDeclaringClass().getSimpleName() + "." + method.getName())
                .setCause(ex)
                .log();
    }

    private static TaskDecorator mdcTaskDecorator() {
        return runnable -> {
            Map<String, String> callerContext = MDC.getCopyOfContextMap();
            return () -> {
                Map<String, String> previousContext = MDC.getCopyOfContextMap();
                try {
                    if (callerContext != null) {
                        MDC.setContextMap(callerContext);
                    } else {
                        MDC.clear();
                    }
                    runnable.run();
                } finally {
                    if (previousContext != null) {
                        MDC.setContextMap(previousContext);
                    } else {
                        MDC.clear();
                    }
                }
            };
        };
    }
}
