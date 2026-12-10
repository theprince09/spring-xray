package dev.princeraj.springxray.error;

/** The repo has no Java source to read: it is empty, or written in another language. */
public class NotJavaException extends RuntimeException {

    public NotJavaException(String message) {
        super(message);
    }

    public static NotJavaException of(int kotlinFiles, int groovyOrScalaFiles) {
        if (kotlinFiles > 0) {
            return new NotJavaException("This repo is written in Kotlin (" + kotlinFiles + " .kt file"
                    + (kotlinFiles == 1 ? "" : "s") + "). Spring X-Ray reads Java code only for now.");
        }
        if (groovyOrScalaFiles > 0) {
            return new NotJavaException("This repo is written in Groovy or Scala. Spring X-Ray reads Java code only for now.");
        }
        return new NotJavaException("No Java source files in this repo. Spring X-Ray reads Java and Spring Boot projects.");
    }
}
