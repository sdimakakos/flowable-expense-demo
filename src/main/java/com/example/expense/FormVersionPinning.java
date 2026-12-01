package com.example.expense;

import org.flowable.common.engine.api.delegate.event.FlowableEngineEventType;
import org.flowable.common.engine.api.delegate.event.FlowableEntityEvent;
import org.flowable.common.engine.api.delegate.event.FlowableEvent;
import org.flowable.common.engine.api.delegate.event.FlowableEventListener;
import org.flowable.spring.SpringProcessEngineConfiguration;
import org.flowable.spring.boot.EngineConfigurationConfigurer;
import org.flowable.task.service.impl.persistence.entity.TaskEntity;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * When Flowable creates a user task that has a formKey, store the current Form.io design version on the task
 * (task-local variable "formVersion"). The task then keeps that design, and its rules, until it is completed,
 * even if someone saves a new version in the builder meanwhile. New tasks get the new version.
 *
 * Runs inside the engine's transaction. Uses the repository directly (not FormDefinitionService),
 * because that service needs the engine and the engine needs this listener.
 */
@Configuration
public class FormVersionPinning {

    @Bean
    EngineConfigurationConfigurer<SpringProcessEngineConfiguration> pinFormVersionOnTaskCreate(FormDefinitionRepository repo) {
        FlowableEventListener listener = new PinListener(repo);
        return config -> {
            Map<String, List<FlowableEventListener>> typed = config.getTypedEventListeners() == null
                    ? new HashMap<>() : new HashMap<>(config.getTypedEventListeners());
            typed.computeIfAbsent(FlowableEngineEventType.TASK_CREATED.name(), k -> new ArrayList<>()).add(listener);
            config.setTypedEventListeners(typed);
        };
    }

    static final class PinListener implements FlowableEventListener {

        private final FormDefinitionRepository repo;

        PinListener(FormDefinitionRepository repo) {
            this.repo = repo;
        }

        @Override
        public void onEvent(FlowableEvent event) {
            if (!(event instanceof FlowableEntityEvent entityEvent)) return;
            if (!(entityEvent.getEntity() instanceof TaskEntity task) || task.getFormKey() == null) return;

            String formKey = task.getFormKey();
            Integer version = repo.latest(formKey).map(FormDefinitionRepository.Row::version)
                    .orElse(new ClassPathResource("forms/" + formKey + ".json").exists() ? 0 : null);
            if (version != null) task.setVariableLocal(TaskFormService.FORM_VERSION_VARIABLE, version);
        }

        /** A task must not be created without its pinned version. */
        @Override
        public boolean isFailOnException() {
            return true;
        }

        @Override
        public boolean isFireOnTransactionLifecycleEvent() {
            return false;
        }

        @Override
        public String getOnTransaction() {
            return null;
        }
    }
}
