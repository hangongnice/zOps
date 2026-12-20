package com.aiops.common;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static org.junit.jupiter.api.Assertions.assertTrue;

class ControllerParameterNamesTest {

    @Test
    void implicitRequestParameterNamesAreAvailableAtRuntime() throws Exception {
        var scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        var controllers = scanner.findCandidateComponents("com.aiops");
        assertTrue(!controllers.isEmpty());
        for (var controller : controllers) {
            for (var method : Class.forName(controller.getBeanClassName()).getDeclaredMethods()) {
                for (var parameter : method.getParameters()) {
                    var query = parameter.getAnnotation(RequestParam.class);
                    var path = parameter.getAnnotation(PathVariable.class);
                    boolean implicitQuery = query != null && query.name().isEmpty() && query.value().isEmpty();
                    boolean implicitPath = path != null && path.name().isEmpty() && path.value().isEmpty();
                    if (implicitQuery || implicitPath) {
                        assertTrue(parameter.isNamePresent(),
                            () -> method + ": compile with -parameters to bind " + parameter);
                    }
                }
            }
        }
    }
}
