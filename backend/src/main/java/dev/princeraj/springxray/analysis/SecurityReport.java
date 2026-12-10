package dev.princeraj.springxray.analysis;

import java.util.List;
import java.util.Map;

/**
 * The Security & Config X-Ray of one repo.
 *
 * @param springSecurity  Spring Security is on the classpath (build file or imports)
 * @param customChain     the repo defines its own SecurityFilterChain / WebSecurityConfigurerAdapter
 * @param rules           URL rules from that chain, in the order Spring checks them
 * @param access          endpoint count per access level
 * @param configFiles     the config files we read, e.g. "src/main/resources/application-prod.yml (prod)"
 */
public record SecurityReport(
        boolean springSecurity,
        boolean customChain,
        List<AccessRule> rules,
        Map<EndpointAccess.Level, Integer> access,
        List<SecurityFinding> findings,
        List<String> configFiles,
        Map<Smell.Severity, Integer> counts) {

    /** One line of authorizeHttpRequests, e.g. requestMatchers(POST, "/api/**").hasRole("ADMIN"). */
    public record AccessRule(List<String> methods, List<String> patterns, boolean anyRequest,
            EndpointAccess.Level level, String roles, String file, int line) {
    }
}
