package com.medizon.web;

import com.medizon.domain.HealthSummarySettings;
import com.medizon.domain.User;
import com.medizon.service.CurrentUser;
import com.medizon.service.HealthSummaryService;
import com.medizon.service.MemberService;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.LocalTime;
import java.util.List;
import java.util.stream.IntStream;

/** The monthly health summary email: on or off, when it goes out, and who it covers (HealthSummaryService). */
@Controller
@RequestMapping("/health-summary")
@RequiredArgsConstructor
public class HealthSummaryController {

    private final HealthSummaryService summaries;
    private final MemberService members;
    private final CurrentUser currentUser;

    @GetMapping
    public String page(Model model) {
        User user = currentUser.get();
        HealthSummarySettings s = summaries.settings(user);
        model.addAttribute("s", s);
        model.addAttribute("people", members.people(user));
        model.addAttribute("days", IntStream.rangeClosed(1, HealthSummaryService.MAX_DAY).boxed().toList());
        model.addAttribute("nextSend", summaries.nextSendText(s));
        return "health-summary";
    }

    @PostMapping
    public String save(@RequestParam(defaultValue = "false") boolean enabled,
                       @RequestParam(required = false) Integer day,
                       @RequestParam(required = false) @DateTimeFormat(pattern = "HH:mm") LocalTime time,
                       @RequestParam(name = "members", required = false) List<Long> memberIds,
                       RedirectAttributes ra) {
        HealthSummarySettings s = summaries.save(currentUser.get(), enabled, day, time, memberIds);
        ra.addFlashAttribute("success", s.isEnabled()
                ? "Monthly health summary is on. Next email: " + summaries.nextSendText(s) + "."
                : "Monthly health summary is off.");
        return "redirect:/health-summary";
    }

    @PostMapping("/sample")
    public String sample(@RequestParam(name = "members", required = false) List<Long> memberIds, RedirectAttributes ra) {
        User user = currentUser.get();
        int n = summaries.sendSample(user, memberIds);
        ra.addFlashAttribute("success", (n == 1 ? "A sample report was" : n + " sample reports were") + " sent to " + user.getEmail() + ".");
        return "redirect:/health-summary";
    }
}
