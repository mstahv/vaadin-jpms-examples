package com.example.jpms.jetty;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import com.vaadin.browserless.BrowserlessTest;
import com.vaadin.browserless.ViewPackages;
import com.vaadin.flow.component.html.NativeButton;
import com.vaadin.flow.component.html.Paragraph;

/**
 * Browserless test of the view. Runs on the class path (see the compiler and
 * Surefire configuration in pom.xml), so the application is in the unnamed
 * module here.
 */
@ViewPackages(classes = ModulesView.class)
class ModulesViewTest extends BrowserlessTest {

    @Test
    void serverRoundTrip() {
        navigate(ModulesView.class);
        test(find(NativeButton.class).withId("round-trip").single()).click();
        assertEquals("Clicked",
                find(Paragraph.class).withId("result").single().getText());
    }
}
