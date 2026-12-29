import java.nio.charset.StandardCharsets;
import java.text.BreakIterator;
import java.util.Base64;
import java.util.Locale;
import java.util.Scanner;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** 앱의 RecommendationEvidence.split과 같은 곳에서 글을 자른다. 한 줄에 글 하나(base64)를 받아 문장이 끝나는 자리(코드 포인트)를 적는다. */
class Split {
    public static void main(String[] arguments) {
        new Scanner(System.in, StandardCharsets.US_ASCII).useDelimiter("\\R").tokens()
                .map(line -> new String(Base64.getDecoder().decode(line), StandardCharsets.UTF_8))
                .forEach(text -> System.out.println(ends(text)));
    }

    private static String ends(String text) {
        BreakIterator boundaries = BreakIterator.getSentenceInstance(Locale.KOREAN);
        boundaries.setText(text);
        boundaries.first();
        return IntStream.generate(boundaries::next).takeWhile(end -> end != BreakIterator.DONE)
                .mapToObj(end -> String.valueOf(text.codePointCount(0, end))).collect(Collectors.joining(" "));
    }
}
