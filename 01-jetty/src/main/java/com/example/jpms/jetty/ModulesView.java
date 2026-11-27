package com.example.jpms.jetty;

import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H1;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.ListItem;
import com.vaadin.flow.component.html.NativeButton;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.html.UnorderedList;
import com.vaadin.flow.component.react.ReactAdapterComponent;
import com.vaadin.flow.router.Route;

/**
 * Lists the modules the application and Flow are loaded in, and does a server
 * round trip and a push from a background thread.
 */
@Route("")
public class ModulesView extends Div {

    public ModulesView() {
        add(new H1("Vaadin Flow on the module path"));
        add(new Paragraph("This is a small Java application with an embedded Jetty server. "
                + "The list below asks the JVM which module each class belongs to."));

        UnorderedList modules = new UnorderedList();
        modules.setId("modules");
        for (Class<?> type : new Class<?>[] { ModulesView.class, Route.class,
                Div.class, ReactAdapterComponent.class,
                tools.jackson.databind.JsonNode.class }) {
            modules.add(new ListItem(type.getSimpleName() + " → "
                    + describe(type.getModule())));
        }
        add(modules);
        Paragraph explanation = new Paragraph(ModulesView.class.getModule().isNamed()
                ? "The application is an explicit module: module-info.java declares its dependencies "
                        + "and keeps its packages internal. Flow can create this view because the "
                        + "application opens its view package specifically to Flow."
                : "The application is on the class path. Its module-info.class is ignored, "
                        + "so the application's module boundaries are not enforced.");
        explanation.setId("module-explanation");
        add(explanation);
        add(new Paragraph("The JPMS snapshots give Flow explicit module descriptors. "
                + "Flow declares its dependencies, so this application gets Jackson and jsoup through "
                + "Flow's transitive requirements. Flow's modules are open for framework reflection; "
                + "the application keeps its own package closed except for the opening to Flow."));
        add(new H2("Try a server round trip and push"));
        add(new Paragraph("Server round trip runs a Java click listener and shows Clicked. "
                + "Push from a thread updates the UI from a background Java thread and shows Pushed. "
                + "These check that normal Flow features work in this launch configuration; "
                + "the buttons themselves are not JPMS features."));

        Paragraph result = new Paragraph();
        result.setId("result");
        NativeButton roundTrip = new NativeButton("Server round trip",
                event -> result.setText("Clicked"));
        roundTrip.setId("round-trip");
        NativeButton push = new NativeButton("Push from a thread", event -> {
            UI ui = event.getSource().getUI().orElseThrow();
            Thread.ofVirtual()
                    .start(() -> ui.access(() -> result.setText("Pushed")));
        });
        push.setId("push");
        add(roundTrip, push, result);
    }

    private static String describe(Module module) {
        if (!module.isNamed()) {
            return "unnamed module";
        }
        return module.getName() + " ("
                + (module.getDescriptor().isAutomatic() ? "automatic"
                        : "explicit")
                + ")";
    }
}
