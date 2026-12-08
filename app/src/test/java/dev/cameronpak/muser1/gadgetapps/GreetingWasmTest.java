package dev.cameronpak.muser1.gadgetapps;

import static org.junit.Assert.assertTrue;

import com.dylibso.chicory.runtime.HostFunction;
import com.dylibso.chicory.runtime.Store;
import com.dylibso.chicory.wasm.Parser;
import com.dylibso.chicory.wasm.types.FunctionType;
import com.dylibso.chicory.wasm.types.ValType;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.Test;

/** Runtime feasibility spike, not a substitute for an Android gadget host. */
public class GreetingWasmTest {
    @Test public void greetingCallsHostAndRespondsToTimer() throws Exception {
        var labels = new ArrayList<String>();
        var store = new Store();
        for (String name : List.of("sys_info", "sys_timer", "ui_create", "ui_set", "ui_set_text", "ui_align", "ui_style", "sys_log")) {
            int arity = switch (name) {
                case "sys_info", "sys_log" -> 1;
                case "ui_create" -> 2;
                case "sys_timer", "ui_set", "ui_set_text" -> 3;
                default -> 4;
            };
            var results = name.equals("sys_log") ? List.<ValType>of() : List.of(ValType.I32);
            store.addFunction(new HostFunction("gadget", name,
                FunctionType.of(Collections.nCopies(arity, ValType.I32), results), (instance, args) -> {
                    if (name.equals("ui_set_text")) labels.add(instance.memory().readCString((int) args[2]));
                    if (name.equals("sys_log")) return null;
                    if (name.equals("sys_info")) return new long[] { args[0] == 2 ? 480 : 640 };
                    return new long[] { 2 };
                }));
        }
        try (var input = getClass().getResourceAsStream("/gadgetapps/hello.wasm")) {
            var instance = store.instantiate("hello", Parser.parse(input.readAllBytes()));
            instance.export("on_start").apply();
            instance.export("on_event").apply(8, 1, 0);
            assertTrue(labels.contains("Hello from Muse"));
            assertTrue(labels.contains("0"));
            assertTrue(labels.contains("1"));
        }
    }
}
