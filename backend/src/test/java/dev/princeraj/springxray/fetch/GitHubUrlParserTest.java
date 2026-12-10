package dev.princeraj.springxray.fetch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

import dev.princeraj.springxray.error.InvalidRepoUrlException;

class GitHubUrlParserTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "https://github.com/spring-projects/spring-petclinic",
            "http://github.com/spring-projects/spring-petclinic/",
            "github.com/spring-projects/spring-petclinic.git",
            "https://www.github.com/spring-projects/spring-petclinic",
            "  spring-projects/spring-petclinic  "
    })
    void acceptsCommonForms(String input) {
        RepoRef ref = GitHubUrlParser.parse(input);
        assertThat(ref.owner()).isEqualTo("spring-projects");
        assertThat(ref.name()).isEqualTo("spring-petclinic");
        assertThat(ref.branch()).isNull();
    }

    @Test
    void readsBranchFromTreeUrl() {
        RepoRef ref = GitHubUrlParser.parse("https://github.com/acme/shop/tree/feature/payments");
        assertThat(ref).isEqualTo(new RepoRef("acme", "shop", "feature/payments"));
    }

    @Test
    void keepsDotsInRepoName() {
        assertThat(GitHubUrlParser.parse("github.com/acme/shop.api").name()).isEqualTo("shop.api");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "https://gitlab.com/acme/shop",
            "git@github.com:acme/shop.git",
            "https://github.com/acme",
            "https://github.com/acme/shop/blob/main/README.md",
            "https://github.com/-acme/shop",
            "https://github.com/acme/..",
            "https://github.com/acme/shop/tree/../../etc",
            "https://evil.com/github.com/acme/shop"
    })
    void rejectsEverythingElse(String input) {
        assertThatThrownBy(() -> GitHubUrlParser.parse(input)).isInstanceOf(InvalidRepoUrlException.class);
    }

    @Test
    void rejectsNull() {
        assertThatThrownBy(() -> GitHubUrlParser.parse(null)).isInstanceOf(InvalidRepoUrlException.class);
    }
}
