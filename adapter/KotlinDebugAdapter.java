import com.sun.jdi.*;
import com.sun.jdi.connect.Connector;
import com.sun.jdi.connect.ListeningConnector;
import com.sun.jdi.connect.AttachingConnector;
import com.sun.jdi.event.*;
import com.sun.jdi.request.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import java.util.regex.*;

/**
 * Adaptador DAP (Debug Adapter Protocol) para Kotlin/JVM sobre a JDI do JDK.
 * Roda direto do fonte: java --add-modules jdk.jdi KotlinDebugAdapter.java
 */
public class KotlinDebugAdapter {

    static final int MAX_CHILDREN = 200;
    static final int MAX_TEXT = 1000;
    static final String[] LIBRARY_CLASSES = {
        "java.*", "javax.*", "jdk.*", "sun.*", "com.sun.*", "kotlin.*", "kotlinx.*"
    };

    static class DebugError extends RuntimeException {
        DebugError(String message) { super(message); }
    }

    /** Ponto de parada pedido pelo editor; pode virar vários na JVM (código inline). */
    static class Breakpoint {
        int id;
        String path, base, pkg, condition, hitCondition, logMessage;
        int line, hits;
        boolean verified;
        final Set<String> places = new HashSet<>();
        final List<BreakpointRequest> requests = new ArrayList<>();
    }

    record FrameRef(ThreadReference thread, int index) {}
    record Child(String name, Value value, String type, Function<Value, Value> setter) {}
    interface Container { List<Child> children() throws Exception; }
    /** Estado de um passo: profundidade da pilha e de funções inline na origem. */
    record StepState(int kind, int frames, int inline) {}

    final InputStream in;
    final OutputStream out;
    final Object stateLock = new Object();
    final ExecutorService stops = Executors.newSingleThreadExecutor(r -> daemon(r, "stops"));

    volatile VirtualMachine vm;
    volatile Process process;
    volatile boolean evaluating, ending;
    boolean attached, showToString = true;
    int seq = 1, nextId = 1, nextBreakpointId = 1;

    ListeningConnector listener;
    Map<String, Connector.Argument> listenerArgs;
    int terminalRequestSeq = -1;
    final List<Thread> outputThreads = new ArrayList<>();

    final Map<String, String> sourceIndex = new ConcurrentHashMap<>();
    final Map<String, List<Breakpoint>> breakpoints = new HashMap<>();
    final Map<Integer, FrameRef> frames = new HashMap<>();
    final Map<Integer, Container> containers = new HashMap<>();
    final Map<Integer, ThreadReference> containerThreads = new HashMap<>();
    final Map<ThreadReference, StepState> steps = new HashMap<>();
    final Map<Long, ObjectReference> exceptions = new HashMap<>();
    boolean breakCaught, breakUncaught = true;

    KotlinDebugAdapter(InputStream in, OutputStream out) {
        this.in = new BufferedInputStream(in);
        this.out = new BufferedOutputStream(out);
    }

    public static void main(String[] args) throws Exception {
        PrintStream protocol = System.out;
        System.setOut(System.err); // nada além do protocolo pode sair em stdout
        KotlinDebugAdapter adapter = new KotlinDebugAdapter(System.in, protocol);
        try {
            adapter.readLoop();
        } finally {
            adapter.shutdown(true);
        }
        System.exit(0);
    }

    static Thread daemon(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        return t;
    }

    // ---------------------------------------------------------------- protocolo

    void readLoop() throws IOException {
        while (true) {
            int length = -1;
            String header;
            while ((header = readHeader()) != null && !header.isEmpty()) {
                if (header.toLowerCase(Locale.ROOT).startsWith("content-length:")) {
                    length = Integer.parseInt(header.substring(15).trim());
                }
            }
            if (header == null) return;
            if (length < 0) continue;
            byte[] body = in.readNBytes(length);
            if (body.length < length) return;
            Map<String, Object> message = obj(new Json(new String(body, StandardCharsets.UTF_8)).parse());
            if ("request".equals(message.get("type"))) {
                if (!dispatch(message)) return;
            } else if ("response".equals(message.get("type"))) {
                onClientResponse(message);
            }
        }
    }

    String readHeader() throws IOException {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') return sb.toString().trim();
            sb.append((char) c);
        }
        return null;
    }

    synchronized int send(Map<String, Object> message) {
        int id = seq++;
        message.put("seq", id);
        byte[] body = Json.write(message).getBytes(StandardCharsets.UTF_8);
        try {
            out.write(("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            out.write(body);
            out.flush();
        } catch (IOException e) {
            // o editor fechou a conexão; o laço de leitura encerra em seguida
        }
        return id;
    }

    void event(String name, Object... body) {
        send(map("type", "event", "event", name, "body", map(body)));
    }

    void respond(Map<String, Object> request, Map<String, Object> body) {
        send(map("type", "response", "request_seq", request.get("seq"), "success", true,
            "command", request.get("command"), "body", body));
    }

    void fail(Map<String, Object> request, String text) {
        send(map("type", "response", "request_seq", request.get("seq"), "success", false,
            "command", request.get("command"), "message", text,
            "body", map("error", map("id", 1, "format", text.replace("{", "(").replace("}", ")"), "showUser", true))));
    }

    void console(String category, String text) {
        event("output", "category", category, "output", text);
    }

    /** Devolve false quando a sessão deve terminar. */
    boolean dispatch(Map<String, Object> request) {
        String command = (String) request.get("command");
        Map<String, Object> args = obj(request.get("arguments"));
        try {
            switch (command) {
                case "launch" -> { launch(request, args); return true; }
                case "attach" -> { attach(request, args); return true; }
                case "disconnect", "terminate" -> {
                    boolean kill = args.get("terminateDebuggee") instanceof Boolean b ? b : !attached;
                    shutdown(kill);
                    respond(request, map());
                    if (command.equals("terminate")) { event("terminated"); return true; }
                    return false;
                }
                default -> { }
            }
            Map<String, Object> body;
            synchronized (stateLock) {
                body = handle(command, args);
            }
            respond(request, body);
            if (command.equals("configurationDone") && vm != null) vm.resume();
        } catch (VMDisconnectedException e) {
            fail(request, "O programa já terminou.");
        } catch (IncompatibleThreadStateException e) {
            fail(request, "A thread não está parada em um ponto que permita isso.");
        } catch (ObjectCollectedException e) {
            fail(request, "O objeto já foi coletado pela JVM.");
        } catch (Exception e) {
            fail(request, describe(e));
        }
        return true;
    }

    static String describe(Throwable e) {
        return e instanceof DebugError ? e.getMessage()
            : e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
    }

    Map<String, Object> handle(String command, Map<String, Object> args) throws Exception {
        return switch (command) {
            case "initialize" -> map(
                "supportsConfigurationDoneRequest", true,
                "supportsConditionalBreakpoints", true,
                "supportsHitConditionalBreakpoints", true,
                "supportsLogPoints", true,
                "supportsEvaluateForHovers", true,
                "supportsSetVariable", true,
                "supportsTerminateRequest", true,
                "supportTerminateDebuggee", true,
                "supportsExceptionInfoRequest", true,
                "supportsDelayedStackTraceLoading", true,
                "exceptionBreakpointFilters", List.of(
                    map("filter", "uncaught", "label", "Exceções não tratadas", "default", true),
                    map("filter", "caught", "label", "Exceções tratadas", "default", false)));
            case "setBreakpoints" -> setBreakpoints(args);
            case "setExceptionBreakpoints" -> setExceptionBreakpoints(args);
            case "configurationDone" -> map();
            case "threads" -> threads();
            case "stackTrace" -> stackTrace(args);
            case "scopes" -> scopes(args);
            case "variables" -> variables(args);
            case "setVariable" -> setVariable(args);
            case "evaluate" -> evaluate(args);
            case "exceptionInfo" -> exceptionInfo(args);
            case "continue" -> { resumeAll(); yield map("allThreadsContinued", true); }
            case "next" -> step(args, StepRequest.STEP_OVER);
            case "stepIn" -> step(args, StepRequest.STEP_INTO);
            case "stepOut" -> step(args, StepRequest.STEP_OUT);
            case "pause" -> pause(args);
            default -> throw new DebugError("Comando não suportado: " + command);
        };
    }

    // ---------------------------------------------------------------- início e fim

    void launch(Map<String, Object> request, Map<String, Object> args) throws Exception {
        showToString = !Boolean.FALSE.equals(args.get("showToString"));
        for (Object path : list(args.get("sourcePaths"))) indexSource((String) path);

        listener = Bootstrap.virtualMachineManager().listeningConnectors().stream()
            .filter(c -> c.transport().name().equals("dt_socket")).findFirst()
            .orElseThrow(() -> new DebugError("Este JDK não tem o transporte de depuração dt_socket."));
        listenerArgs = listener.defaultArguments();
        listenerArgs.get("localAddress").setValue("127.0.0.1");
        listenerArgs.get("port").setValue("0");
        listenerArgs.get("timeout").setValue("30000");
        String address = listener.startListening(listenerArgs);
        String port = address.substring(address.lastIndexOf(':') + 1);

        List<String> command = new ArrayList<>();
        command.add((String) args.get("javaExec"));
        command.add("-agentlib:jdwp=transport=dt_socket,server=n,suspend=y,address=127.0.0.1:" + port);
        boolean internal = "internalConsole".equals(args.get("console"));
        command.add("-Dfile.encoding=UTF-8");
        if (internal) {
            command.add("-Dstdout.encoding=UTF-8");
            command.add("-Dstderr.encoding=UTF-8");
        }
        for (Object a : list(args.get("vmArgs"))) command.add((String) a);
        command.add("-cp");
        command.add(String.join(File.pathSeparator, strings(args.get("classPath"))));
        command.add((String) args.get("mainClass"));
        for (Object a : list(args.get("args"))) command.add((String) a);

        String cwd = (String) args.get("cwd");
        Map<String, Object> env = obj(args.get("env"));
        if (internal) {
            ProcessBuilder builder = new ProcessBuilder(command).directory(new File(cwd));
            env.forEach((k, v) -> { if (v == null) builder.environment().remove(k); else builder.environment().put(k, v.toString()); });
            process = builder.start();
            process.getOutputStream().close();
            pump(process.getInputStream(), "stdout");
            pump(process.getErrorStream(), "stderr");
            process.onExit().thenRun(() -> { if (vm == null) stopListening(); });
        } else {
            terminalRequestSeq = send(map("type", "request", "command", "runInTerminal", "arguments",
                map("kind", "externalTerminal".equals(args.get("console")) ? "external" : "integrated",
                    "title", "Kotlin: " + args.get("mainClass"), "cwd", cwd, "args", command, "env", env)));
        }

        daemon(() -> {
            try {
                VirtualMachine machine = listener.accept(listenerArgs);
                stopListening();
                connected(machine);
                respond(request, map());
                event("initialized");
            } catch (Exception e) {
                if (!ending) {
                    fail(request, "O programa terminou ou não respondeu antes de o depurador conectar. Veja a saída do programa.");
                    event("terminated");
                }
            }
        }, "connect").start();
    }

    void attach(Map<String, Object> request, Map<String, Object> args) {
        attached = true;
        showToString = !Boolean.FALSE.equals(args.get("showToString"));
        for (Object path : list(args.get("sourcePaths"))) indexSource((String) path);
        Object host = args.getOrDefault("hostName", "127.0.0.1");
        int port = num(args.get("port"), 5005);
        try {
            AttachingConnector connector = Bootstrap.virtualMachineManager().attachingConnectors().stream()
                .filter(c -> c.transport().name().equals("dt_socket")).findFirst().orElseThrow();
            Map<String, Connector.Argument> options = connector.defaultArguments();
            options.get("hostname").setValue(host.toString());
            options.get("port").setValue(String.valueOf(port));
            connected(connector.attach(options));
            respond(request, map());
            event("initialized");
        } catch (Exception e) {
            fail(request, "Não foi possível conectar a " + host + ":" + port + " (" + describe(e) + ").");
        }
    }

    void onClientResponse(Map<String, Object> message) {
        if (num(message.get("request_seq"), -2) == terminalRequestSeq && !Boolean.TRUE.equals(message.get("success"))) {
            console("stderr", "Não foi possível abrir o terminal: " + message.get("message") + "\n");
            stopListening();
        }
    }

    synchronized void stopListening() {
        if (listener == null) return;
        try {
            listener.stopListening(listenerArgs);
        } catch (Exception e) {
            // já estava fechado
        }
        listener = null;
    }

    void connected(VirtualMachine machine) {
        machine.setDebugTraceMode(VirtualMachine.TRACE_NONE);
        ClassPrepareRequest prepare = machine.eventRequestManager().createClassPrepareRequest();
        for (String pattern : LIBRARY_CLASSES) prepare.addClassExclusionFilter(pattern);
        prepare.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
        prepare.enable();
        vm = machine;
        synchronized (stateLock) { applyExceptionRequests(); }
        daemon(this::eventLoop, "events").start();
    }

    void pump(InputStream stream, String category) {
        Thread t = daemon(() -> {
            try (Reader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
                char[] buffer = new char[4096];
                int n;
                while ((n = reader.read(buffer)) > 0) console(category, new String(buffer, 0, n));
            } catch (IOException e) {
                // o processo terminou
            }
        }, category);
        outputThreads.add(t);
        t.start();
    }

    void shutdown(boolean kill) {
        ending = true;
        stopListening();
        VirtualMachine machine = vm;
        if (machine != null) {
            try {
                if (kill) machine.exit(130); else machine.dispose();
            } catch (Exception e) {
                // a JVM depurada já terminou
            }
        }
        if (kill && process != null) process.destroy();
    }

    void finished() {
        for (Thread t : outputThreads) {
            try { t.join(2000); } catch (InterruptedException e) { return; }
        }
        if (process != null) {
            try {
                if (process.waitFor(2, TimeUnit.SECONDS)) event("exited", "exitCode", process.exitValue());
            } catch (InterruptedException e) {
                return;
            }
        }
        event("terminated");
    }

    // ---------------------------------------------------------------- eventos da JVM

    void eventLoop() {
        EventQueue queue = vm.eventQueue();
        try {
            while (true) {
                EventSet set = queue.remove();
                boolean resume = true;
                List<LocatableEvent> pending = new ArrayList<>();
                for (Event e : set) {
                    if (e instanceof VMStartEvent) resume = false; // configurationDone libera
                    else if (e instanceof ClassPrepareEvent c) bindAll(c.referenceType());
                    else if (e instanceof VMDisconnectEvent) { finished(); return; }
                    else if (e instanceof LocatableEvent l && !evaluating) pending.add(l);
                }
                if (!pending.isEmpty()) {
                    // fora desta thread: condições invocam métodos, que podem gerar novos eventos
                    stops.execute(() -> onStop(set, pending));
                } else if (resume) {
                    set.resume();
                }
            }
        } catch (VMDisconnectedException e) {
            finished();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    void onStop(EventSet set, List<LocatableEvent> events) {
        synchronized (stateLock) {
            try {
                String reason = null, text = null;
                ThreadReference thread = events.get(0).thread();
                List<Object> hit = new ArrayList<>();
                for (LocatableEvent e : events) {
                    if (e instanceof BreakpointEvent b) {
                        Breakpoint bp = (Breakpoint) b.request().getProperty("breakpoint");
                        if (shouldStop(bp, thread)) { reason = "breakpoint"; hit.add(bp.id); }
                    } else if (e instanceof ExceptionEvent x) {
                        reason = "exception";
                        text = x.exception().referenceType().name();
                        exceptions.put(thread.uniqueID(), x.exception());
                    } else if (e instanceof StepEvent && reason == null) {
                        StepState state = steps.get(thread);
                        clearSteps(thread);
                        if (state != null && !stepArrived(thread, state)) requestStep(thread, state);
                        else reason = "step";
                    }
                }
                if (reason == null) { set.resume(); return; }
                clearSteps(thread);
                Map<String, Object> body = map("reason", reason, "threadId", (int) thread.uniqueID(), "allThreadsStopped", true);
                if (text != null) body.put("text", text);
                if (!hit.isEmpty()) body.put("hitBreakpointIds", hit);
                send(map("type", "event", "event", "stopped", "body", body));
            } catch (VMDisconnectedException e) {
                // terminou enquanto o evento era tratado
            } catch (Exception e) {
                console("stderr", "Erro no depurador: " + describe(e) + "\n");
                set.resume();
            }
        }
    }

    boolean shouldStop(Breakpoint bp, ThreadReference thread) {
        FrameRef frame = new FrameRef(thread, 0);
        if (bp.condition != null) {
            try {
                if (!new Evaluator(frame, bp.condition).run().equals(vm.mirrorOf(true))) return false;
            } catch (Exception e) {
                console("stderr", "Condição inválida na linha " + bp.line + " (" + bp.condition + "): " + describe(e) + "\n");
                return true;
            }
        }
        bp.hits++;
        if (bp.hitCondition != null && !hitMatches(bp.hitCondition, bp.hits)) return false;
        if (bp.logMessage == null) return true;
        Matcher m = Pattern.compile("\\{([^{}]+)}").matcher(bp.logMessage);
        StringBuilder text = new StringBuilder();
        while (m.find()) {
            String shown;
            try {
                shown = plain(new Evaluator(frame, m.group(1)).run(), thread);
            } catch (Exception e) {
                shown = "<" + describe(e) + ">";
            }
            m.appendReplacement(text, Matcher.quoteReplacement(shown));
        }
        m.appendTail(text);
        console("console", text + "\n");
        return false;
    }

    static boolean hitMatches(String condition, int hits) {
        Matcher m = Pattern.compile("\\s*(>=|<=|==|=|>|<|%)?\\s*(\\d+)\\s*").matcher(condition);
        if (!m.matches()) return true;
        int n = Integer.parseInt(m.group(2));
        return switch (m.group(1) == null ? "==" : m.group(1)) {
            case ">=" -> hits >= n;
            case "<=" -> hits <= n;
            case ">" -> hits > n;
            case "<" -> hits < n;
            case "%" -> n != 0 && hits % n == 0;
            default -> hits == n;
        };
    }

    // ---------------------------------------------------------------- fontes e breakpoints

    void indexSource(String path) {
        sourceIndex.put(packageOf(path) + "/" + Paths.get(path).getFileName(), path);
    }

    static String packageOf(String path) {
        try {
            Matcher m = Pattern.compile("(?m)^\\s*package\\s+([\\w.`]+)").matcher(Files.readString(Paths.get(path)));
            return m.find() ? m.group(1).replace("`", "").replace('.', '/') : "";
        } catch (IOException e) {
            return "";
        }
    }

    static String folder(String sourcePath) {
        String path = sourcePath.replace('\\', '/');
        int slash = path.lastIndexOf('/');
        return slash < 0 ? "" : path.substring(0, slash);
    }

    /** Caminho no disco do fonte de uma posição, ou null se for de biblioteca. */
    String pathOf(Location location) {
        try {
            return sourceIndex.get(folder(location.sourcePath()) + "/" + location.sourceName());
        } catch (AbsentInformationException e) {
            return null;
        }
    }

    Map<String, Object> setBreakpoints(Map<String, Object> args) {
        String path = (String) obj(args.get("source")).get("path");
        if (path == null) throw new DebugError("Arquivo sem caminho no disco.");
        indexSource(path);
        List<Object> result = new ArrayList<>();
        synchronized (breakpoints) {
            for (Breakpoint old : breakpoints.getOrDefault(path, List.of())) {
                if (vm != null) vm.eventRequestManager().deleteEventRequests(old.requests);
            }
            List<Breakpoint> current = new ArrayList<>();
            for (Object item : list(args.get("breakpoints"))) {
                Map<String, Object> wanted = obj(item);
                Breakpoint bp = new Breakpoint();
                bp.id = nextBreakpointId++;
                bp.path = path;
                bp.base = Paths.get(path).getFileName().toString();
                bp.pkg = packageOf(path);
                bp.line = num(wanted.get("line"), 0);
                bp.condition = text(wanted.get("condition"));
                bp.hitCondition = text(wanted.get("hitCondition"));
                bp.logMessage = text(wanted.get("logMessage"));
                current.add(bp);
            }
            breakpoints.put(path, current);
            if (vm != null && !current.isEmpty()) {
                for (ReferenceType type : vm.allClasses()) {
                    if (!isLibrary(type.name()) && type.isPrepared()) {
                        for (Breakpoint bp : current) bind(bp, type);
                    }
                }
            }
            for (Breakpoint bp : current) result.add(breakpointInfo(bp));
        }
        return map("breakpoints", result);
    }

    static Map<String, Object> breakpointInfo(Breakpoint bp) {
        Map<String, Object> info = map("id", bp.id, "verified", bp.verified, "line", bp.line);
        if (!bp.verified) info.put("message", "Aguardando a classe ser carregada, ou a linha não tem código executável.");
        return info;
    }

    static boolean isLibrary(String name) {
        if (name.startsWith("[") || name.endsWith("[]")) return true;
        for (String pattern : LIBRARY_CLASSES) {
            if (name.startsWith(pattern.substring(0, pattern.length() - 1))) return true;
        }
        return false;
    }

    void bindAll(ReferenceType type) {
        synchronized (breakpoints) {
            for (List<Breakpoint> group : breakpoints.values()) {
                for (Breakpoint bp : group) {
                    boolean before = bp.verified;
                    bind(bp, type);
                    if (bp.verified && !before) event("breakpoint", "reason", "changed", "breakpoint", breakpointInfo(bp));
                }
            }
        }
    }

    void bind(Breakpoint bp, ReferenceType type) {
        try {
            for (Location location : type.locationsOfLine(null, bp.base, bp.line)) {
                if (!folder(location.sourcePath()).equals(bp.pkg)) continue;
                // um por método e por cópia inline, para não parar várias vezes na mesma linha
                String place = type.name() + "#" + location.method().name() + location.method().signature()
                    + "#" + location.lineNumber("Java");
                if (!bp.places.add(place)) continue;
                BreakpointRequest request = vm.eventRequestManager().createBreakpointRequest(location);
                request.putProperty("breakpoint", bp);
                request.setSuspendPolicy(EventRequest.SUSPEND_ALL);
                request.enable();
                bp.requests.add(request);
                bp.verified = true;
            }
        } catch (AbsentInformationException | ClassNotPreparedException | ObjectCollectedException e) {
            // classe sem informação de linhas
        }
    }

    Map<String, Object> setExceptionBreakpoints(Map<String, Object> args) {
        List<Object> filters = list(args.get("filters"));
        breakCaught = filters.contains("caught");
        breakUncaught = filters.contains("uncaught");
        if (vm != null) applyExceptionRequests();
        return map();
    }

    void applyExceptionRequests() {
        EventRequestManager manager = vm.eventRequestManager();
        manager.deleteEventRequests(new ArrayList<>(manager.exceptionRequests()));
        if (breakUncaught) {
            ExceptionRequest request = manager.createExceptionRequest(null, false, true);
            request.setSuspendPolicy(EventRequest.SUSPEND_ALL);
            request.enable();
        }
        if (breakCaught) {
            ExceptionRequest request = manager.createExceptionRequest(null, true, false);
            for (String pattern : LIBRARY_CLASSES) request.addClassExclusionFilter(pattern);
            request.setSuspendPolicy(EventRequest.SUSPEND_ALL);
            request.enable();
        }
    }

    Map<String, Object> exceptionInfo(Map<String, Object> args) {
        ThreadReference thread = thread(args);
        ObjectReference exception = exceptions.get(thread.uniqueID());
        if (exception == null) throw new DebugError("Não há exceção nesta thread.");
        String message;
        try {
            Value value = invoke(thread, exception, "getMessage", List.of());
            message = value == null ? "" : plain(value, thread);
        } catch (Exception e) {
            message = "";
        }
        return map("exceptionId", exception.referenceType().name(), "description", message, "breakMode", "always");
    }

    // ---------------------------------------------------------------- execução

    void forgetStop() {
        frames.clear();
        containers.clear();
        containerThreads.clear();
        exceptions.clear();
    }

    void resumeAll() {
        forgetStop();
        machine().resume();
    }

    VirtualMachine machine() {
        if (vm == null) throw new DebugError("O programa ainda não iniciou.");
        return vm;
    }

    Map<String, Object> pause(Map<String, Object> args) {
        machine().suspend();
        ThreadReference target = null;
        for (ThreadReference t : vm.allThreads()) {
            if (t.uniqueID() == num(args.get("threadId"), 0)) target = t;
            else if (target == null && !isInternal(t)) target = t;
        }
        if (target == null) target = vm.allThreads().get(0);
        event("stopped", "reason", "pause", "threadId", (int) target.uniqueID(), "allThreadsStopped", true);
        return map();
    }

    Map<String, Object> step(Map<String, Object> args, int kind) throws Exception {
        ThreadReference thread = thread(args);
        clearSteps(thread);
        requestStep(thread, new StepState(kind, thread.frameCount(), inlineDepth(thread)));
        resumeAll();
        return map();
    }

    void requestStep(ThreadReference thread, StepState state) {
        StepRequest request = vm.eventRequestManager().createStepRequest(thread, StepRequest.STEP_LINE, state.kind());
        for (String pattern : LIBRARY_CLASSES) request.addClassExclusionFilter(pattern);
        request.addCountFilter(1);
        request.setSuspendPolicy(EventRequest.SUSPEND_ALL);
        request.enable();
        steps.put(thread, state);
    }

    void clearSteps(ThreadReference thread) {
        steps.remove(thread);
        EventRequestManager manager = vm.eventRequestManager();
        List<StepRequest> old = new ArrayList<>();
        for (StepRequest r : manager.stepRequests()) if (r.thread().equals(thread)) old.add(r);
        manager.deleteEventRequests(old);
    }

    /** Evita parar em corpo de função inline da stdlib ou, no "step over", em qualquer inline. */
    boolean stepArrived(ThreadReference thread, StepState state) throws Exception {
        Location location = thread.frame(0).location();
        if (pathOf(location) == null) return false;
        return state.kind() != StepRequest.STEP_OVER || thread.frameCount() != state.frames()
            || inlineDepth(thread) <= state.inline();
    }

    /** O kotlinc marca cada função inline ativa com uma variável local "$i$f$nome". */
    static int inlineDepth(ThreadReference thread) throws IncompatibleThreadStateException {
        try {
            int depth = 0;
            for (LocalVariable v : thread.frame(0).visibleVariables()) if (v.name().startsWith("$i$f$")) depth++;
            return depth;
        } catch (AbsentInformationException e) {
            return 0;
        }
    }

    // ---------------------------------------------------------------- inspeção

    ThreadReference thread(Map<String, Object> args) {
        int id = num(args.get("threadId"), 0);
        for (ThreadReference t : machine().allThreads()) if ((int) t.uniqueID() == id) return t;
        throw new DebugError("A thread não existe mais.");
    }

    Map<String, Object> threads() {
        List<Object> result = new ArrayList<>();
        if (vm != null) {
            for (ThreadReference t : vm.allThreads()) {
                if (!isInternal(t) || t.isAtBreakpoint()) result.add(map("id", (int) t.uniqueID(), "name", t.name()));
            }
        }
        return map("threads", result);
    }

    /** Threads da própria JVM (Finalizer, Common-Cleaner...), que só poluiriam a pilha. */
    static boolean isInternal(ThreadReference t) {
        ThreadGroupReference group = t.threadGroup();
        return group != null && (group.name().equals("system") || group.name().equals("InnocuousThreadGroup"));
    }

    Map<String, Object> stackTrace(Map<String, Object> args) throws Exception {
        ThreadReference thread = thread(args);
        int total = thread.frameCount();
        int start = Math.min(num(args.get("startFrame"), 0), total);
        int levels = num(args.get("levels"), 0);
        int end = levels <= 0 ? total : Math.min(total, start + levels);
        List<Object> result = new ArrayList<>();
        for (int i = start; i < end; i++) {
            Location location = thread.frame(i).location();
            String path = pathOf(location);
            int id = nextId++;
            frames.put(id, new FrameRef(thread, i));
            String type = location.declaringType().name();
            Map<String, Object> frame = map("id", id, "column", 1, "line", Math.max(0, location.lineNumber()),
                "name", type.substring(type.lastIndexOf('.') + 1) + "." + location.method().name());
            if (path != null && location.lineNumber() > 0) { // sem linha: ponte gerada pelo compilador
                frame.put("source", map("name", Paths.get(path).getFileName().toString(), "path", path));
            } else {
                frame.put("presentationHint", "subtle");
            }
            result.add(frame);
        }
        return map("stackFrames", result, "totalFrames", total);
    }

    Map<String, Object> scopes(Map<String, Object> args) {
        FrameRef ref = frame(args.get("frameId"));
        int id = container(ref.thread(), () -> locals(ref));
        return map("scopes", List.of(map("name", "Locais", "presentationHint", "locals", "variablesReference", id, "expensive", false)));
    }

    FrameRef frame(Object id) {
        FrameRef ref = frames.get(num(id, -1));
        if (ref == null) throw new DebugError("O programa precisa estar parado.");
        return ref;
    }

    int container(ThreadReference thread, Container c) {
        int id = nextId++;
        containers.put(id, c);
        containerThreads.put(id, thread);
        return id;
    }

    /** Nome como no código: sem os sufixos que o compilador usa em código inline. */
    static String localName(String raw) {
        String name = raw.replaceAll("(\\$iv)+$", "");
        int slash = name.indexOf('\\');
        if (slash > 0) name = name.substring(0, slash);
        return name.startsWith("$this$") ? "this@" + name.substring(6) : name;
    }

    static boolean hiddenLocal(String raw) {
        return raw.startsWith("$i$") || raw.startsWith("$completion") || raw.endsWith("$iv") || raw.contains("$iv\\");
    }

    static Map<String, LocalVariable> visibleLocals(StackFrame frame) {
        Map<String, LocalVariable> result = new LinkedHashMap<>();
        try {
            for (LocalVariable v : frame.visibleVariables()) {
                if (!hiddenLocal(v.name())) result.put(localName(v.name()), v);
            }
        } catch (AbsentInformationException e) {
            // código compilado sem variáveis locais
        }
        return result;
    }

    List<Child> locals(FrameRef ref) throws Exception {
        StackFrame frame = ref.thread().frame(ref.index());
        List<Child> result = new ArrayList<>();
        ObjectReference self = frame.thisObject();
        if (self != null) result.add(new Child("this", self, self.referenceType().name(), null));
        for (Map.Entry<String, LocalVariable> entry : visibleLocals(frame).entrySet()) {
            LocalVariable v = entry.getValue();
            result.add(new Child(entry.getKey(), frame.getValue(v), v.typeName(), value -> {
                try {
                    Value converted = coerce(value, v.typeName(), ref.thread());
                    ref.thread().frame(ref.index()).setValue(v, converted);
                    return converted;
                } catch (DebugError e) {
                    throw e;
                } catch (Exception e) {
                    throw new DebugError(describe(e));
                }
            }));
        }
        return result;
    }

    Map<String, Object> variables(Map<String, Object> args) throws Exception {
        int ref = num(args.get("variablesReference"), 0);
        Container container = containers.get(ref);
        if (container == null) throw new DebugError("O programa já avançou.");
        List<Object> result = new ArrayList<>();
        for (Child child : container.children()) {
            Map<String, Object> shown = show(child.value(), child.type(), containerThreads.get(ref));
            shown.put("name", child.name());
            if (child.setter() == null) shown.put("presentationHint", map("attributes", List.of("readOnly")));
            result.add(shown);
        }
        return map("variables", result);
    }

    Map<String, Object> setVariable(Map<String, Object> args) throws Exception {
        int ref = num(args.get("variablesReference"), 0);
        Container container = containers.get(ref);
        if (container == null) throw new DebugError("O programa já avançou.");
        ThreadReference thread = containerThreads.get(ref);
        Value value = new Evaluator(new FrameRef(thread, 0), (String) args.get("value")).run();
        for (Child child : container.children()) {
            if (!child.name().equals(args.get("name"))) continue;
            if (child.setter() == null) break;
            return show(child.setter().apply(value), child.type(), thread);
        }
        throw new DebugError("Esta variável não pode ser alterada.");
    }

    Map<String, Object> evaluate(Map<String, Object> args) throws Exception {
        if (args.get("frameId") == null) throw new DebugError("O programa precisa estar parado para avaliar expressões.");
        FrameRef ref = frame(args.get("frameId"));
        Value value = new Evaluator(ref, (String) args.get("expression")).run();
        Map<String, Object> shown = show(value, value == null ? "Nothing?" : value.type().name(), ref.thread());
        shown.put("result", shown.remove("value"));
        return shown;
    }

    Map<String, Object> show(Value value, String declared, ThreadReference thread) {
        int ref = 0;
        if (value instanceof ObjectReference o && !(value instanceof StringReference) && unboxField(o) == null) {
            ref = container(thread, () -> objectChildren(o, thread));
        }
        String type = value instanceof ObjectReference o ? o.referenceType().name() : declared;
        return map("value", display(value, thread), "type", kotlinType(type), "variablesReference", ref);
    }

    static String kotlinType(String name) {
        return switch (name) {
            case "int", "java.lang.Integer" -> "Int";
            case "long", "java.lang.Long" -> "Long";
            case "double", "java.lang.Double" -> "Double";
            case "float", "java.lang.Float" -> "Float";
            case "short", "java.lang.Short" -> "Short";
            case "byte", "java.lang.Byte" -> "Byte";
            case "char", "java.lang.Character" -> "Char";
            case "boolean", "java.lang.Boolean" -> "Boolean";
            case "void" -> "Unit";
            case "java.lang.String" -> "String";
            case "java.lang.Object" -> "Any";
            default -> {
                if (!name.endsWith("[]")) yield name;
                String item = name.substring(0, name.length() - 2);
                yield item.matches("int|long|double|float|short|byte|char|boolean")
                    ? kotlinType(item) + "Array" : "Array<" + kotlinType(item) + ">";
            }
        };
    }

    static Field unboxField(ObjectReference o) {
        return o.referenceType().name().matches("java\\.lang\\.(Integer|Long|Double|Float|Short|Byte|Character|Boolean)")
            ? o.referenceType().fieldByName("value") : null;
    }

    static Value unbox(Value value) {
        if (value instanceof ObjectReference o) {
            Field field = unboxField(o);
            if (field != null) return o.getValue(field);
        }
        return value;
    }

    static String cut(String text) {
        return text.length() > MAX_TEXT ? text.substring(0, MAX_TEXT) + "…" : text;
    }

    String display(Value boxed, ThreadReference thread) {
        Value value = unbox(boxed);
        if (value instanceof StringReference s) return '"' + cut(s.value()).replace("\n", "\\n") + '"';
        if (value instanceof CharValue c) return "'" + c.value() + "'";
        return plain(value, thread);
    }

    /** Texto do valor como o println mostraria. */
    String plain(Value boxed, ThreadReference thread) {
        Value value = unbox(boxed);
        if (value == null) return "null";
        if (value instanceof VoidValue) return "Unit";
        if (value instanceof StringReference s) return cut(s.value());
        if (!(value instanceof ObjectReference o)) return value.toString();
        String name = o.referenceType().name();
        String simple = name.substring(name.lastIndexOf('.') + 1);
        if (o instanceof ArrayReference a) return kotlinType(name) + " (size = " + a.length() + ")";
        try {
            if (isA(o, "java.util.Collection") || isA(o, "java.util.Map")) {
                return simple + " (size = " + invoke(thread, o, "size", List.of()) + ")";
            }
            if (showToString && o.referenceType() instanceof ClassType type) {
                Method method = type.concreteMethodByName("toString", "()Ljava/lang/String;");
                if (method != null && !method.declaringType().name().equals("java.lang.Object")
                        && invoke(thread, o, method, List.of()) instanceof StringReference s) return cut(s.value());
            }
        } catch (VMDisconnectedException e) {
            throw e;
        } catch (Exception e) {
            // sem invocação possível (ex.: pausa manual): mostra só a identidade
        }
        return simple + "@" + o.uniqueID();
    }

    static boolean isA(ObjectReference o, String interfaceName) {
        return o.referenceType() instanceof ClassType type
            && type.allInterfaces().stream().anyMatch(i -> i.name().equals(interfaceName));
    }

    List<Child> objectChildren(ObjectReference o, ThreadReference thread) throws Exception {
        if (o instanceof ArrayReference array) return arrayChildren(array, thread, true);
        try {
            if (isA(o, "java.util.Collection") && invoke(thread, o, "toArray", List.of()) instanceof ArrayReference array) {
                return arrayChildren(array, thread, false);
            }
            if (isA(o, "java.util.Map") && invoke(thread, o, "entrySet", List.of()) instanceof ObjectReference entries
                    && invoke(thread, entries, "toArray", List.of()) instanceof ArrayReference array) {
                List<Child> result = new ArrayList<>();
                for (Value item : array.getValues(0, Math.min(array.length(), MAX_CHILDREN))) {
                    ObjectReference entry = (ObjectReference) item;
                    Value value = invoke(thread, entry, "getValue", List.of());
                    result.add(new Child("[" + display(invoke(thread, entry, "getKey", List.of()), thread) + "]",
                        value, "java.lang.Object", null));
                }
                return result;
            }
        } catch (VMDisconnectedException e) {
            throw e;
        } catch (Exception e) {
            // cai para os campos internos
        }
        List<Child> result = new ArrayList<>();
        for (Field field : o.referenceType().allFields()) {
            if (field.isStatic()) continue;
            result.add(new Child(field.name(), o.getValue(field), field.typeName(), field.isFinal() ? null : value -> {
                try {
                    Value converted = coerce(value, field.typeName(), thread);
                    o.setValue(field, converted);
                    return converted;
                } catch (InvalidTypeException | ClassNotLoadedException e) {
                    throw new DebugError(describe(e));
                }
            }));
        }
        return result;
    }

    List<Child> arrayChildren(ArrayReference array, ThreadReference thread, boolean writable) {
        List<Child> result = new ArrayList<>();
        String name = array.referenceType().name();
        String item = name.substring(0, name.length() - 2);
        int shown = Math.min(array.length(), MAX_CHILDREN);
        List<Value> values = shown == 0 ? List.of() : array.getValues(0, shown);
        for (int i = 0; i < shown; i++) {
            int index = i;
            result.add(new Child("[" + i + "]", values.get(i), item, !writable ? null : value -> {
                try {
                    Value converted = coerce(value, item, thread);
                    array.setValue(index, converted);
                    return converted;
                } catch (InvalidTypeException | ClassNotLoadedException e) {
                    throw new DebugError(describe(e));
                }
            }));
        }
        return result;
    }

    // ---------------------------------------------------------------- invocação e conversão

    Value invoke(ThreadReference thread, ObjectReference target, String name, List<Value> args) throws Exception {
        return invoke(thread, target, findMethod(target.referenceType(), name, args, false), args);
    }

    static Method findMethod(ReferenceType type, String name, List<Value> args, boolean onlyStatic) {
        Method fallback = null;
        for (Method m : type.methodsByName(name)) {
            if (m.isAbstract() && type instanceof ClassType || onlyStatic && !m.isStatic()) continue;
            List<String> types = m.argumentTypeNames();
            if (types.size() != args.size()) continue;
            boolean exact = true;
            for (int i = 0; i < types.size(); i++) {
                exact &= args.get(i) != null && args.get(i).type().name().equals(types.get(i));
            }
            if (exact) return m;
            if (fallback == null) fallback = m;
        }
        if (fallback != null) return fallback;
        throw new DebugError("Função não encontrada: " + name + " com " + args.size() + " argumento(s).");
    }

    Value invoke(ThreadReference thread, Object target, Method method, List<Value> args) throws Exception {
        List<Value> converted = new ArrayList<>();
        List<String> types = method.argumentTypeNames();
        for (int i = 0; i < args.size(); i++) converted.add(coerce(args.get(i), types.get(i), thread));
        boolean outer = evaluating;
        evaluating = true;
        try {
            int options = ObjectReference.INVOKE_SINGLE_THREADED;
            if (!method.isStatic()) return ((ObjectReference) target).invokeMethod(thread, method, converted, options);
            ReferenceType type = method.declaringType();
            return type instanceof InterfaceType i ? i.invokeMethod(thread, method, converted, options)
                : ((ClassType) type).invokeMethod(thread, method, converted, options);
        } catch (InvocationException e) {
            throw new DebugError("A expressão lançou " + e.exception().referenceType().name() + ".");
        } finally {
            evaluating = outer;
        }
    }

    /** Ajusta um valor ao tipo de destino: conversão numérica, boxing e unboxing. */
    Value coerce(Value value, String type, ThreadReference thread) {
        Value raw = unbox(value);
        switch (type) {
            case "int", "long", "short", "byte", "double", "float" -> {
                if (!(raw instanceof PrimitiveValue p) || raw instanceof BooleanValue || raw instanceof CharValue) break;
                return switch (type) {
                    case "int" -> vm.mirrorOf(p.intValue());
                    case "long" -> vm.mirrorOf(p.longValue());
                    case "short" -> vm.mirrorOf(p.shortValue());
                    case "byte" -> vm.mirrorOf(p.byteValue());
                    case "double" -> vm.mirrorOf(p.doubleValue());
                    default -> vm.mirrorOf(p.floatValue());
                };
            }
            case "boolean" -> { if (raw instanceof BooleanValue) return raw; }
            case "char" -> { if (raw instanceof CharValue) return raw; }
            default -> {
                if (!(value instanceof PrimitiveValue)) return value;
                String primitive = switch (type) {
                    case "java.lang.Long" -> "long";
                    case "java.lang.Double" -> "double";
                    case "java.lang.Float" -> "float";
                    case "java.lang.Short" -> "short";
                    case "java.lang.Byte" -> "byte";
                    default -> value.type().name();
                };
                return box(coerce(value, primitive, thread), thread);
            }
        }
        throw new DebugError("Valor incompatível com o tipo " + kotlinType(type) + ".");
    }

    Value box(Value value, ThreadReference thread) {
        String name = switch (value.type().name()) {
            case "int" -> "Integer";
            case "char" -> "Character";
            default -> kotlinType(value.type().name());
        };
        try {
            ReferenceType type = vm.classesByName("java.lang." + name).get(0);
            for (Method m : type.methodsByName("valueOf")) {
                if (m.argumentTypeNames().equals(List.of(value.type().name()))) return invoke(thread, type, m, List.of(value));
            }
        } catch (DebugError e) {
            throw e;
        } catch (Exception e) {
            throw new DebugError(describe(e));
        }
        throw new DebugError("Não foi possível converter o valor.");
    }

    // ---------------------------------------------------------------- expressões

    /** Avalia um subconjunto de Kotlin: literais, operadores, propriedades, índices e chamadas. */
    class Evaluator {
        static final Pattern TOKEN = Pattern.compile(
            "\\s*(?:(\\d[\\d_]*(?:\\.\\d+)?(?:[eE][+-]?\\d+)?[fFL]?)|([\\p{L}_][\\p{L}\\p{N}_]*(?:@[\\p{L}_][\\p{L}\\p{N}_]*)?)"
            + "|(\"(?:\\\\.|[^\"\\\\])*\")|('(?:\\\\.|[^'\\\\])')|(===|!==|==|!=|<=|>=|&&|\\|\\||\\?\\.|\\?:|!!|[-+*/%<>!().,\\[\\]]))");
        final FrameRef ref;
        final ThreadReference thread;
        final List<String> tokens = new ArrayList<>();
        int at = 0;
        /** Ramos não executados de &&, || e ?: são lidos sem avaliar. */
        int skipping = 0;

        Evaluator(FrameRef ref, String source) {
            this.ref = ref;
            this.thread = ref.thread();
            Matcher m = TOKEN.matcher(source);
            int end = 0;
            while (end < source.length() && m.region(end, source.length()).lookingAt()) {
                tokens.add(m.group().trim());
                end = m.end();
            }
            if (!source.substring(end).isBlank()) {
                throw new DebugError("Expressão não suportada perto de: " + source.substring(end).trim());
            }
            if (tokens.isEmpty()) throw new DebugError("Expressão vazia.");
        }

        Value run() throws Exception {
            Value value = or();
            if (at < tokens.size()) throw new DebugError("Expressão não suportada perto de: " + tokens.get(at));
            return value;
        }

        String peek() { return at < tokens.size() ? tokens.get(at) : ""; }
        boolean accept(String token) { if (!peek().equals(token)) return false; at++; return true; }
        void expect(String token) { if (!accept(token)) throw new DebugError("Era esperado \"" + token + "\"."); }

        boolean bool(Value value) {
            if (unbox(value) instanceof BooleanValue b) return b.value();
            throw new DebugError("Era esperado um valor Boolean.");
        }

        Value or() throws Exception {
            Value left = and();
            while (accept("||")) {
                boolean done = skipping > 0 || bool(left);
                if (done) skipping++;
                Value right = and();
                if (done) skipping--; else left = vm.mirrorOf(bool(right));
            }
            return left;
        }

        Value and() throws Exception {
            Value left = equality();
            while (accept("&&")) {
                boolean done = skipping > 0 || !bool(left);
                if (done) skipping++;
                Value right = equality();
                if (done) skipping--; else left = vm.mirrorOf(bool(right));
            }
            return left;
        }

        Value equality() throws Exception {
            Value left = comparison();
            while (Set.of("==", "!=", "===", "!==").contains(peek())) {
                String op = tokens.get(at++);
                Value right = comparison();
                if (skipping > 0) continue;
                boolean same = op.length() == 3 ? Objects.equals(left, right) : equal(left, right);
                left = vm.mirrorOf(same == op.startsWith("="));
            }
            return left;
        }

        boolean equal(Value a, Value b) throws Exception {
            a = unbox(a);
            b = unbox(b);
            if (a == null || b == null) return a == b;
            if (a instanceof StringReference x && b instanceof StringReference y) return x.value().equals(y.value());
            if (isNumber(a) && isNumber(b)) return compare(a, b) == 0;
            if (a instanceof ObjectReference x && b instanceof ObjectReference) {
                return bool(invoke(thread, x, "equals", List.of(b)));
            }
            return a.equals(b);
        }

        Value comparison() throws Exception {
            Value left = elvis();
            while (Set.of("<", ">", "<=", ">=").contains(peek())) {
                String op = tokens.get(at++);
                Value right = elvis();
                if (skipping > 0) continue;
                int order = compare(unbox(left), unbox(right));
                left = vm.mirrorOf(switch (op) {
                    case "<" -> order < 0;
                    case ">" -> order > 0;
                    case "<=" -> order <= 0;
                    default -> order >= 0;
                });
            }
            return left;
        }

        int compare(Value a, Value b) {
            if (a instanceof StringReference x && b instanceof StringReference y) return x.value().compareTo(y.value());
            if (a instanceof CharValue x && b instanceof CharValue y) return Character.compare(x.value(), y.value());
            if (!isNumber(a) || !isNumber(b)) throw new DebugError("Estes valores não podem ser comparados.");
            PrimitiveValue x = (PrimitiveValue) a, y = (PrimitiveValue) b;
            return isReal(a) || isReal(b) ? Double.compare(x.doubleValue(), y.doubleValue()) : Long.compare(x.longValue(), y.longValue());
        }

        Value elvis() throws Exception {
            Value left = additive();
            while (accept("?:")) {
                boolean done = skipping > 0 || left != null;
                if (done) skipping++;
                Value right = additive();
                if (done) skipping--; else left = right;
            }
            return left;
        }

        Value additive() throws Exception {
            Value left = multiplicative();
            while (peek().equals("+") || peek().equals("-")) {
                String op = tokens.get(at++);
                Value right = multiplicative();
                if (skipping == 0) left = arithmetic(op, left, right);
            }
            return left;
        }

        Value multiplicative() throws Exception {
            Value left = unary();
            while (Set.of("*", "/", "%").contains(peek())) {
                String op = tokens.get(at++);
                Value right = unary();
                if (skipping == 0) left = arithmetic(op, left, right);
            }
            return left;
        }

        static boolean isNumber(Value v) {
            return v instanceof PrimitiveValue && !(v instanceof BooleanValue) && !(v instanceof CharValue);
        }

        static boolean isReal(Value v) { return v instanceof DoubleValue || v instanceof FloatValue; }

        Value arithmetic(String op, Value boxedA, Value boxedB) {
            Value a = unbox(boxedA), b = unbox(boxedB);
            if (op.equals("+") && a instanceof StringReference) return vm.mirrorOf(plain(a, thread) + plain(b, thread));
            if (!isNumber(a) || !isNumber(b)) throw new DebugError("Operação não suportada entre estes valores: " + op);
            PrimitiveValue x = (PrimitiveValue) a, y = (PrimitiveValue) b;
            if (isReal(a) || isReal(b)) {
                double p = x.doubleValue(), q = y.doubleValue();
                double result = switch (op) {
                    case "+" -> p + q;
                    case "-" -> p - q;
                    case "*" -> p * q;
                    case "/" -> p / q;
                    default -> p % q;
                };
                return a instanceof DoubleValue || b instanceof DoubleValue ? vm.mirrorOf(result) : vm.mirrorOf((float) result);
            }
            long p = x.longValue(), q = y.longValue();
            if (q == 0 && (op.equals("/") || op.equals("%"))) throw new DebugError("Divisão por zero.");
            long result = switch (op) {
                case "+" -> p + q;
                case "-" -> p - q;
                case "*" -> p * q;
                case "/" -> p / q;
                default -> p % q;
            };
            return a instanceof LongValue || b instanceof LongValue ? vm.mirrorOf(result) : vm.mirrorOf((int) result);
        }

        Value unary() throws Exception {
            if (accept("!")) {
                Value value = unary();
                return skipping > 0 ? null : vm.mirrorOf(!bool(value));
            }
            if (accept("-")) {
                Value value = unary();
                return skipping > 0 ? null : arithmetic("-", vm.mirrorOf(0), value);
            }
            return postfix();
        }

        Value postfix() throws Exception {
            Value value = primary();
            while (true) {
                if (accept("!!")) {
                    if (skipping == 0 && value == null) throw new DebugError("O valor é null.");
                } else if (accept("[")) {
                    Value index = or();
                    expect("]");
                    if (skipping == 0) value = element(value, index);
                } else if (peek().equals(".") || peek().equals("?.")) {
                    boolean safe = tokens.get(at++).equals("?.");
                    String name = name();
                    boolean isNull = safe && value == null && skipping == 0;
                    if (isNull) skipping++;
                    List<Value> args = accept("(") ? arguments() : null;
                    if (isNull) skipping--;
                    else if (skipping == 0) value = member(value, name, args);
                } else {
                    return value;
                }
            }
        }

        String name() {
            String token = peek();
            if (token.isEmpty() || !Character.isLetter(token.charAt(0)) && token.charAt(0) != '_') {
                throw new DebugError("Era esperado um nome.");
            }
            at++;
            return token;
        }

        List<Value> arguments() throws Exception {
            List<Value> args = new ArrayList<>();
            if (accept(")")) return args;
            do args.add(or()); while (accept(","));
            expect(")");
            return args;
        }

        Value element(Value target, Value index) throws Exception {
            if (target instanceof ArrayReference array) {
                int i = ((PrimitiveValue) coerce(index, "int", thread)).intValue();
                if (i < 0 || i >= array.length()) throw new DebugError("Índice fora do array: " + i);
                return array.getValue(i);
            }
            if (target instanceof StringReference s) return invoke(thread, s, "charAt", List.of(index));
            if (target instanceof ObjectReference o) return invoke(thread, o, "get", List.of(index));
            throw new DebugError("Este valor não aceita índice.");
        }

        Value member(Value target, String name, List<Value> args) throws Exception {
            if (target == null) throw new DebugError("Não é possível acessar \"" + name + "\" de null.");
            if (target instanceof PrimitiveValue) target = box(target, thread);
            ObjectReference o = (ObjectReference) target;
            if (args != null) return invoke(thread, o, name, args);
            if (o instanceof ArrayReference array && name.equals("size")) return vm.mirrorOf(array.length());
            Optional<Value> value = property(o, name);
            if (value != null) return value.orElse(null);
            throw new DebugError("Propriedade não encontrada: " + name);
        }

        /** null quando a propriedade não existe; Optional vazio quando o valor é null. */
        Optional<Value> property(ObjectReference o, String name) throws Exception {
            String capital = Character.toUpperCase(name.charAt(0)) + name.substring(1);
            for (String getter : new String[] {"get" + capital, name.startsWith("is") ? name : null}) {
                if (getter == null) continue;
                for (Method m : o.referenceType().methodsByName(getter)) {
                    if (m.argumentTypeNames().isEmpty() && !m.isStatic() && !m.isAbstract()) {
                        return Optional.ofNullable(invoke(thread, o, m, List.of()));
                    }
                }
            }
            String method = switch (name) {
                case "size", "length", "values" -> name;
                case "keys" -> "keySet";
                case "entries" -> "entrySet";
                default -> null;
            };
            if (method != null && !o.referenceType().methodsByName(method).isEmpty()) {
                return Optional.ofNullable(invoke(thread, o, method, List.of()));
            }
            Field field = o.referenceType().fieldByName(name);
            return field == null || field.isStatic() ? null : Optional.ofNullable(o.getValue(field));
        }

        Value primary() throws Exception {
            if (accept("(")) {
                Value value = or();
                expect(")");
                return value;
            }
            if (at >= tokens.size()) throw new DebugError("Expressão incompleta.");
            String token = tokens.get(at++);
            char first = token.charAt(0);
            if (Character.isDigit(first)) return number(token.replace("_", ""));
            if (first == '"') {
                if (Pattern.compile("(?<!\\\\)\\$[\\p{L}_{]").matcher(token).find()) {
                    throw new DebugError("Templates de string não são suportados; use + para concatenar.");
                }
                return skipping > 0 ? null : vm.mirrorOf(unescape(token));
            }
            if (first == '\'') return vm.mirrorOf(unescape(token).charAt(0));
            switch (token) {
                case "true": return vm.mirrorOf(true);
                case "false": return vm.mirrorOf(false);
                case "null": return null;
                default:
            }
            if (!Character.isLetter(first) && first != '_') throw new DebugError("Expressão não suportada perto de: " + token);
            List<Value> args = accept("(") ? arguments() : null;
            return skipping > 0 ? null : args != null ? call(token, args) : identifier(token);
        }

        Value number(String token) {
            try {
                if (token.endsWith("L")) return vm.mirrorOf(Long.parseLong(token.substring(0, token.length() - 1)));
                if (token.matches(".*[fF]")) return vm.mirrorOf(Float.parseFloat(token));
                if (token.matches(".*[.eE].*")) return vm.mirrorOf(Double.parseDouble(token));
                long value = Long.parseLong(token);
                return value == (int) value ? vm.mirrorOf((int) value) : vm.mirrorOf(value);
            } catch (NumberFormatException e) {
                throw new DebugError("Número inválido: " + token);
            }
        }

        String unescape(String token) {
            StringBuilder sb = new StringBuilder();
            for (int i = 1; i < token.length() - 1; i++) {
                char c = token.charAt(i);
                if (c == '\\') {
                    c = token.charAt(++i);
                    c = switch (c) { case 'n' -> '\n'; case 't' -> '\t'; case 'r' -> '\r'; case 'b' -> '\b'; default -> c; };
                }
                sb.append(c);
            }
            return sb.toString();
        }

        Value identifier(String name) throws Exception {
            StackFrame frame = thread.frame(ref.index());
            ObjectReference self = frame.thisObject();
            if (name.equals("this") && self != null) return self;
            LocalVariable local = visibleLocals(frame).get(name);
            if (local != null) return frame.getValue(local);
            ReferenceType owner = frame.location().declaringType();
            if (self != null) {
                Optional<Value> value = property(self, name);
                if (value != null) return value.orElse(null);
            }
            Field field = owner.fieldByName(name);
            if (field != null && field.isStatic()) return owner.getValue(field);
            throw new DebugError("Nome não encontrado aqui: " + name);
        }

        Value call(String name, List<Value> args) throws Exception {
            StackFrame frame = thread.frame(ref.index());
            ObjectReference self = frame.thisObject();
            ReferenceType owner = frame.location().declaringType();
            if (self != null && !self.referenceType().methodsByName(name).isEmpty()) return invoke(thread, self, name, args);
            return invoke(thread, owner, findMethod(owner, name, args, true), args);
        }
    }

    // ---------------------------------------------------------------- utilidades e JSON

    static Map<String, Object> map(Object... pairs) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) result.put((String) pairs[i], pairs[i + 1]);
        return result;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> obj(Object value) { return value instanceof Map<?, ?> m ? (Map<String, Object>) m : map(); }

    @SuppressWarnings("unchecked")
    static List<Object> list(Object value) { return value instanceof List<?> l ? (List<Object>) l : List.of(); }

    static List<String> strings(Object value) { return list(value).stream().map(String::valueOf).toList(); }

    static int num(Object value, int fallback) { return value instanceof Number n ? n.intValue() : fallback; }

    static String text(Object value) { return value instanceof String s && !s.isBlank() ? s : null; }

    static class Json {
        final String s;
        int i = 0;

        Json(String s) { this.s = s; }

        Object parse() {
            space();
            char c = s.charAt(i);
            if (c == '{') {
                Map<String, Object> result = new LinkedHashMap<>();
                i++;
                space();
                if (s.charAt(i) == '}') { i++; return result; }
                while (true) {
                    space();
                    String key = string();
                    space();
                    i++; // :
                    result.put(key, parse());
                    space();
                    if (s.charAt(i++) == '}') return result;
                }
            }
            if (c == '[') {
                List<Object> result = new ArrayList<>();
                i++;
                space();
                if (s.charAt(i) == ']') { i++; return result; }
                while (true) {
                    result.add(parse());
                    space();
                    if (s.charAt(i++) == ']') return result;
                }
            }
            if (c == '"') return string();
            if (s.startsWith("true", i)) { i += 4; return true; }
            if (s.startsWith("false", i)) { i += 5; return false; }
            if (s.startsWith("null", i)) { i += 4; return null; }
            int start = i;
            while (i < s.length() && "+-.eE0123456789".indexOf(s.charAt(i)) >= 0) i++;
            return Double.valueOf(s.substring(start, i));
        }

        void space() { while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++; }

        String string() {
            StringBuilder sb = new StringBuilder();
            i++;
            while (s.charAt(i) != '"') {
                char c = s.charAt(i++);
                if (c == '\\') {
                    c = s.charAt(i++);
                    switch (c) {
                        case 'n' -> c = '\n';
                        case 't' -> c = '\t';
                        case 'r' -> c = '\r';
                        case 'b' -> c = '\b';
                        case 'f' -> c = '\f';
                        case 'u' -> { c = (char) Integer.parseInt(s.substring(i, i + 4), 16); i += 4; }
                        default -> { }
                    }
                }
                sb.append(c);
            }
            i++;
            return sb.toString();
        }

        static String write(Object value) {
            StringBuilder sb = new StringBuilder();
            write(value, sb);
            return sb.toString();
        }

        static void write(Object value, StringBuilder sb) {
            if (value instanceof Map<?, ?> m) {
                sb.append('{');
                String separator = "";
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    sb.append(separator);
                    write(e.getKey().toString(), sb);
                    sb.append(':');
                    write(e.getValue(), sb);
                    separator = ",";
                }
                sb.append('}');
            } else if (value instanceof List<?> l) {
                sb.append('[');
                String separator = "";
                for (Object item : l) {
                    sb.append(separator);
                    write(item, sb);
                    separator = ",";
                }
                sb.append(']');
            } else if (value instanceof Double d && d == Math.rint(d)) {
                sb.append(d.longValue()); // ids vindos do editor voltam como inteiros
            } else if (value == null || value instanceof Number || value instanceof Boolean) {
                sb.append(value);
            } else {
                sb.append('"');
                for (char c : value.toString().toCharArray()) {
                    if (c == '"' || c == '\\') sb.append('\\').append(c);
                    else if (c < 0x20 || Character.isSurrogate(c)) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
                }
                sb.append('"');
            }
        }
    }
}
