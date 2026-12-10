package dev.princeraj.springxray.analysis;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import dev.princeraj.springxray.analysis.ArchitectureGraph.EdgeType;
import dev.princeraj.springxray.analysis.ArchitectureGraph.Mode;
import dev.princeraj.springxray.analysis.ArchitectureGraph.Node;
import dev.princeraj.springxray.fetch.RepoRef;
import dev.princeraj.springxray.fetch.RepoSnapshot;
import dev.princeraj.springxray.fetch.SourceFile;

/** A console library app with no framework, laid out the way course projects usually are. */
class PlainJavaModeTest {

    private static RepoAnalyzer.Analysis a;

    private static SourceFile src(String path, String content) {
        return new SourceFile(path, content, (int) content.lines().count(), false);
    }

    @BeforeAll
    static void analyze() {
        List<SourceFile> files = List.of(
                src("App.java", """
                        import ui.ConsoleMenu;
                        public class App {
                            public static void main(String[] args) {
                                ConsoleMenu.start();
                                // Book b = new Book("ignored, it's a comment");
                            }
                        }
                        """),
                src("ui/ConsoleMenu.java", """
                        package ui;
                        import facade.LibraryResource;
                        public class ConsoleMenu {
                            private static final LibraryResource lib = LibraryResource.getInstance();
                            private static final int MAX_TRIES = 3;
                            public static void start() { }
                        }
                        """),
                src("facade/LibraryResource.java", """
                        package facade;
                        import service.*;
                        import model.Book;
                        public class LibraryResource {
                            private static final LibraryResource INSTANCE = new LibraryResource();
                            private final LoanService loans = LoanService.getInstance();
                            public static LibraryResource getInstance() { return INSTANCE; }
                            public Book find(String isbn) { return null; }
                        }
                        """),
                src("service/LoanService.java", """
                        package service;
                        import model.*;
                        import java.util.*;
                        public class LoanService {
                            private static final LoanService instance = new LoanService();
                            private final Map<String, List<Loan>> byMember = new HashMap<>();
                            public static LoanService getInstance() { return instance; }
                            public Loan lend(Book book, Member m) { return new Loan(book, m); }
                        }
                        """),
                src("model/Book.java", "package model;\npublic class Book implements Lendable { private String isbn; }\n"),
                src("model/Member.java", "package model;\npublic class Member { private String name; }\n"),
                src("model/Loan.java", """
                        package model;
                        public class Loan {
                            private final Book book;
                            private final Member member;
                            public Loan(Book book, Member member) { this.book = book; this.member = member; }
                        }
                        """),
                src("model/Lendable.java", "package model;\npublic interface Lendable { }\n"),
                src("util/Dates.java", "package util;\npublic final class Dates { }\n"));

        RepoSnapshot snap = new RepoSnapshot(new RepoRef("me", "library", "main"), RepoSnapshot.BuildTool.UNKNOWN,
                false, files, 0);
        a = new RepoAnalyzer(new JavaSourceParser()).analyze(snap);
    }

    private static Node node(String name) {
        return a.graph().nodes().stream().filter(n -> n.name().equals(name)).findFirst().orElseThrow();
    }

    private static boolean uses(String from, String to) {
        return a.graph().edges().stream().anyMatch(e -> e.type() == EdgeType.USES
                && node(from).id().equals(e.from()) && node(to).id().equals(e.to()));
    }

    @Test
    void switchesToPlainJavaMode() {
        assertThat(a.graph().mode()).isEqualTo(Mode.PLAIN_JAVA);
    }

    @Test
    void infersLayersFromNamesAndPackages() {
        assertThat(node("App").kind()).isEqualTo(ClassKind.APPLICATION);           // has main()
        assertThat(node("ConsoleMenu").kind()).isEqualTo(ClassKind.CONTROLLER);    // ui package + Menu suffix
        assertThat(node("LibraryResource").kind()).isEqualTo(ClassKind.CONTROLLER); // Resource suffix
        assertThat(node("LoanService").kind()).isEqualTo(ClassKind.SERVICE);
        assertThat(node("Book").kind()).isEqualTo(ClassKind.ENTITY);               // model package
        assertThat(node("Dates").kind()).isEqualTo(ClassKind.OTHER);               // util stays a helper
        assertThat(node("Book").inferred()).isTrue();
        assertThat(node("Dates").inferred()).isFalse();
    }

    @Test
    void usesEdgesFollowStaticCallsSingletonsAndGenerics() {
        assertThat(uses("App", "ConsoleMenu")).isTrue();                // ConsoleMenu.start()
        assertThat(uses("ConsoleMenu", "LibraryResource")).isTrue();    // static field + getInstance()
        assertThat(uses("LibraryResource", "LoanService")).isTrue();
        assertThat(uses("LibraryResource", "Book")).isTrue();           // return type
        assertThat(uses("LoanService", "Loan")).isTrue();               // inside Map<String, List<Loan>>
        assertThat(uses("LoanService", "Member")).isTrue();             // parameter
        assertThat(uses("Loan", "Book")).isTrue();
    }

    @Test
    void noFalseEdges() {
        assertThat(uses("App", "Book")).isFalse();                      // only mentioned in a comment
        assertThat(a.graph().edges()).noneMatch(e -> e.from().equals(e.to()));
        assertThat(a.graph().edges()).noneMatch(e -> e.type() == EdgeType.INJECTS || e.type() == EdgeType.MANAGES);
        // Book implements Lendable is an IMPLEMENTS edge, not a duplicate USES
        assertThat(a.graph().edges().stream()
                .filter(e -> e.from().equals(node("Book").id()) && e.to().equals(node("Lendable").id())))
                .extracting(ArchitectureGraph.Edge::type).containsExactly(EdgeType.IMPLEMENTS);
    }

    @Test
    void modelClassesAreNotPassedOffAsDatabaseTables() {
        assertThat(a.entities().entities()).isEmpty();
        assertThat(a.endpoints()).isEmpty();
    }
}
