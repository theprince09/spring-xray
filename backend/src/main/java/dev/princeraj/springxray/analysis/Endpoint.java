package dev.princeraj.springxray.analysis;

import java.util.List;

/** One HTTP route, e.g. GET /owners/{ownerId} handled by OwnerController#showOwner. */
public record Endpoint(
        String httpMethod,       // GET, POST, PUT, DELETE, PATCH, or ANY for a bare @RequestMapping
        String path,
        String controllerId,
        String controllerName,
        String handler,
        List<Param> params,
        String returnType,
        String file,
        int line,
        List<FlowStep> flow,     // controller → services → repositories → tables
        EndpointAccess access) { // who may call it, from the security config and method annotations

    Endpoint withFlow(List<FlowStep> f) {
        return new Endpoint(httpMethod, path, controllerId, controllerName, handler, params, returnType, file, line, f,
                access);
    }

    Endpoint withAccess(EndpointAccess a) {
        return new Endpoint(httpMethod, path, controllerId, controllerName, handler, params, returnType, file, line, flow,
                a);
    }


    public enum Source { PATH, QUERY, BODY, HEADER, COOKIE, FORM }

    public record Param(String name, String type, Source source, boolean required) {
    }
}
