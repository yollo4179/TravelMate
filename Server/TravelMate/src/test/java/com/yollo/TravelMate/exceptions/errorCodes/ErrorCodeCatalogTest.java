package com.yollo.TravelMate.exceptions.errorCodes;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AssignableTypeFilter;

/**
 * MDs/error_codes.md의 코드 표와 실제 ErrorType enum을 비교한다.
 * 다른 세션과 팀원이 이 문서를 믿고 쓰므로, 코드와 문서가 어긋나면 여기서 실패시킨다.
 */
class ErrorCodeCatalogTest {

    // 테스트는 Server/TravelMate에서 돈다.
    private static final Path CATALOG = Path.of("../../MDs/error_codes.md");
    private static final Pattern TABLE_CODE = Pattern.compile("^\\|[^|]*\\|[^|]*\\|[^|]*\\|[^|]*\\| `(ERR_[A-Z_0-9]+)` \\|");

    @Test
    void every_error_type_code_is_unique() {
        List<String> codes = allErrorTypes().stream().map(ErrorType::getCode).toList();
        assertThat(codes).doesNotHaveDuplicates();
    }

    @Test
    void catalog_lists_exactly_the_codes_in_enums() throws IOException {
        Set<String> inEnums = allErrorTypes().stream().map(ErrorType::getCode).collect(Collectors.toSet());
        Set<String> inCatalog = Files.readAllLines(CATALOG).stream()
                .map(TABLE_CODE::matcher)
                .filter(Matcher::find)
                .map(matcher -> matcher.group(1))
                .collect(Collectors.toSet());

        assertThat(inCatalog)
                .as("MDs/error_codes.md 코드 표를 enum과 맞추세요")
                .isEqualTo(inEnums);
    }

    private static List<ErrorType> allErrorTypes() {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AssignableTypeFilter(ErrorType.class));
        return scanner.findCandidateComponents("com.yollo.TravelMate").stream()
                .map(BeanDefinition::getBeanClassName)
                .map(ErrorCodeCatalogTest::load)
                .filter(Class::isEnum)
                .flatMap(type -> Arrays.stream(type.getEnumConstants()))
                .map(ErrorType.class::cast)
                .toList();
    }

    private static Class<?> load(String className) {
        try {
            return Class.forName(className);
        } catch (ClassNotFoundException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
