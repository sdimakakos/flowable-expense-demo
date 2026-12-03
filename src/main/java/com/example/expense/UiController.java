package com.example.expense;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * The React app (frontend/, built into static/) is one page, index.html; it shows the page for the address itself.
 * Opening one of its addresses directly (a bookmark, a reload) must therefore return index.html too.
 * The old page names redirect to their new addresses.
 */
@Controller
public class UiController {

    /** Managers only, like the APIs they use (SecurityConfig). */
    static final String[] MANAGER_PAGES = {"/form-builder", "/process-modeller"};

    @GetMapping({"/form-builder", "/process-modeller"})
    public String page() {
        return "forward:/index.html";
    }

    @GetMapping("/builder.html")
    public String oldBuilder() {
        return "redirect:/form-builder";
    }

    @GetMapping("/modeler.html")
    public String oldModeller() {
        return "redirect:/process-modeller";
    }
}
