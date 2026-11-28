package coral.sandbox;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import coral.worker.StageFailure;

/**
 * Reads the JUnit XML reports Maven Surefire writes, as copied out of the validator. The files come from a run where
 * candidate code executed, so the parser refuses DOCTYPEs and external entities. A report that cannot be read, is
 * oversized, or holds fewer test cases than it declares makes the whole result unreadable (a StageFailure).
 */
public final class TestReports {

    public enum Outcome { PASSED, FAILED, SKIPPED }

    /** One test. For a failure, {@code type}, {@code message} and {@code detail} (the stack trace) are filled in. */
    public record TestCase(String className, String name, Outcome outcome, String type, String message, String detail) {

        /** The failure as one text, starting like a stack trace: "type: message". */
        /** "class#name", the identity recorded for a baseline test. */
        public String id() {
            return className + "#" + name;
        }

        public String failureText() {
            return (type == null ? "" : type) + (message == null ? "" : ": " + message) + "\n" + (detail == null ? "" : detail);
        }
    }

    static final long MAX_REPORT_BYTES = 2_000_000;

    private TestReports() {
    }

    public static List<TestCase> read(Path folder) {
        List<TestCase> cases = new ArrayList<>();
        if (!Files.isDirectory(folder)) {
            return cases;
        }
        try (Stream<Path> files = Files.list(folder)) {
            for (Path file : files.filter(f -> f.getFileName().toString().matches("TEST-.*\\.xml")).sorted().toList()) {
                if (Files.size(file) > MAX_REPORT_BYTES) {
                    throw new StageFailure("unreadable test report " + file.getFileName() + ": larger than "
                            + MAX_REPORT_BYTES / 1_000_000 + " MB");
                }
                cases.addAll(parse(file));
            }
        } catch (IOException e) {
            throw new StageFailure("could not read the test reports: " + e.getMessage(), e);
        }
        return cases;
    }

    private static List<TestCase> parse(Path file) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setExpandEntityReferences(false);
            DocumentBuilder builder = factory.newDocumentBuilder();
            Element suite = builder.parse(file.toFile()).getDocumentElement();
            NodeList testcases = suite.getElementsByTagName("testcase");
            String declared = suite.getAttribute("tests");
            if (!declared.isEmpty() && Integer.parseInt(declared.strip()) != testcases.getLength()) {
                throw new StageFailure("incomplete test report " + file.getFileName() + ": it declares " + declared
                        + " tests but contains " + testcases.getLength());
            }
            List<TestCase> cases = new ArrayList<>();
            for (int i = 0; i < testcases.getLength(); i++) {
                Element test = (Element) testcases.item(i);
                Element problem = first(test, "failure", "error");
                Outcome outcome = problem != null ? Outcome.FAILED : first(test, "skipped") != null ? Outcome.SKIPPED : Outcome.PASSED;
                cases.add(new TestCase(test.getAttribute("classname"), test.getAttribute("name"), outcome,
                        problem == null ? null : problem.getAttribute("type"),
                        problem == null ? null : problem.getAttribute("message"),
                        problem == null ? null : problem.getTextContent().strip()));
            }
            return cases;
        } catch (StageFailure e) {
            throw e;
        } catch (Exception e) {
            throw new StageFailure("unreadable test report " + file.getFileName() + ": " + e.getMessage(), e);
        }
    }

    private static Element first(Element parent, String... names) {
        for (String name : names) {
            NodeList found = parent.getElementsByTagName(name);
            if (found.getLength() > 0) {
                return (Element) found.item(0);
            }
        }
        return null;
    }
}
