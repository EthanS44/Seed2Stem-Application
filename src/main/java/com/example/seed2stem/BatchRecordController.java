package com.example.seed2stem;

import jakarta.servlet.http.HttpSession;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.ArrayList;
import java.util.List;

/** Batch records: the list of batches and each batch's running log. Managers and developers only. */
@Controller
@RequestMapping("/batch-records")
public class BatchRecordController {

    /** Plants stay in veg about 3 weeks after cloning (assumed for now). */
    static final int VEG_DAYS = 21;
    /** About 3 months from transfer to harvest. */
    static final int FLOWER_DAYS = 90;

    private final BatchRecordService batchRecordService;
    private final BatchRecordExportService exportService;

    public BatchRecordController(BatchRecordService batchRecordService,
                                 BatchRecordExportService exportService) {
        this.batchRecordService = batchRecordService;
        this.exportService = exportService;
    }

    @GetMapping
    @Transactional(readOnly = true)
    public String list(HttpSession session, Model model) {
        if (!canView(session)) return redirectFor(session);

        List<BatchRow> rows = new ArrayList<>();
        for (Batch b : batchRecordService.allBatches()) {
            rows.add(new BatchRow(b, batchRecordService.totalsFor(b)));
        }
        model.addAttribute("rows", rows);
        model.addAttribute("pendingNewBatches", batchRecordService.pendingNewBatches());
        model.addAttribute("isDeveloper", isDeveloper(session));
        return "batch-records";
    }

    /** Developers: add a batch that already existed when Seed2Stem went live. */
    @GetMapping("/existing")
    public String existingForm(HttpSession session, Model model) {
        if (!isDeveloper(session)) return redirectFor(session);
        fillExistingForm(model);
        return "batch-existing";
    }

    @PostMapping("/existing")
    public String addExisting(@RequestParam(required = false) String batchCode,
                              @RequestParam(required = false) String varietyName,
                              @RequestParam(required = false) BatchSource source,
                              @RequestParam(required = false) Room room,
                              @RequestParam(required = false) OpeningStage stage,
                              @RequestParam(required = false) Integer plants,
                              @RequestParam(required = false) Double wetKg,
                              HttpSession session, Model model, RedirectAttributes flash) {
        if (!isDeveloper(session)) return redirectFor(session);
        try {
            Batch b = batchRecordService.addExistingBatch(batchCode, varietyName, source, room, stage, plants, wetKg);
            flash.addFlashAttribute("success", "Added " + b.getBatchCode() + ".");
            return "redirect:/batch-records/" + b.getId();
        } catch (BatchRecordException ex) {
            fillExistingForm(model);
            model.addAttribute("error", ex.getMessage());
            model.addAttribute("batchCode", batchCode);
            model.addAttribute("varietyName", varietyName);
            model.addAttribute("source", source);
            model.addAttribute("room", room);
            model.addAttribute("stage", stage);
            model.addAttribute("plants", plants);
            model.addAttribute("wetKg", wetKg);
            return "batch-existing";
        }
    }

    private static void fillExistingForm(Model model) {
        model.addAttribute("sources", BatchSource.values());
        model.addAttribute("rooms", Room.values());
        model.addAttribute("stages", OpeningStage.values());
    }

    @GetMapping("/{id}")
    @Transactional(readOnly = true)
    public String detail(@PathVariable Long id, HttpSession session, Model model) {
        if (!canView(session)) return redirectFor(session);

        Batch batch = batchRecordService.findBatch(id).orElse(null);
        if (batch == null) return "redirect:/batch-records";

        BatchTotals totals = batchRecordService.totalsFor(batch);
        model.addAttribute("batch", batch);
        model.addAttribute("totals", totals);
        model.addAttribute("log", batchRecordService.logFor(batch));
        model.addAttribute("expectedTransfer", batch.getStartDate().plusDays(VEG_DAYS));
        model.addAttribute("expectedHarvest", totals.getFirstTransferDate() != null
                ? totals.getFirstTransferDate().plusDays(FLOWER_DAYS) : null);
        boolean developer = isDeveloper(session);
        model.addAttribute("isDeveloper", developer);
        if (developer) model.addAttribute("entryCount", batchRecordService.entryCountFor(batch));
        return "batch-record-detail";
    }

    /** Developers: delete a batch and its batch-record entries. */
    @PostMapping("/{id}/delete")
    public String delete(@PathVariable Long id, HttpSession session, RedirectAttributes flash) {
        if (!isDeveloper(session)) return redirectFor(session);
        try {
            String code = batchRecordService.deleteBatch(id);
            flash.addFlashAttribute("success", "Deleted " + code + ".");
        } catch (BatchRecordException ex) {
            flash.addFlashAttribute("error", ex.getMessage());
        }
        return "redirect:/batch-records";
    }

    @GetMapping("/{id}/export.xlsx")
    public ResponseEntity<byte[]> export(@PathVariable Long id, HttpSession session) {
        if (!canView(session)) return ResponseEntity.status(403).build();
        Batch batch = batchRecordService.findBatch(id).orElse(null);
        if (batch == null) return ResponseEntity.notFound().build();

        byte[] bytes = exportService.export(batch);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"Batch-Record-" + batch.getBatchCode() + ".xlsx\"")
                .contentType(MediaType.parseMediaType(
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(bytes);
    }

    private static boolean canView(HttpSession session) {
        User user = (User) session.getAttribute("loggedInUser");
        return user != null && (user.getAccountType() == AccountType.MANAGER
                || user.getAccountType() == AccountType.DEVELOPER);
    }

    private static boolean isDeveloper(HttpSession session) {
        User user = (User) session.getAttribute("loggedInUser");
        return user != null && user.getAccountType() == AccountType.DEVELOPER;
    }

    private static String redirectFor(HttpSession session) {
        return session.getAttribute("loggedInUser") == null
                ? "redirect:/auth/login" : "redirect:/dashboard/home-dashboard";
    }

    public static class BatchRow {
        private final Batch batch;
        private final BatchTotals totals;

        BatchRow(Batch batch, BatchTotals totals) {
            this.batch = batch;
            this.totals = totals;
        }

        public Batch getBatch() { return batch; }
        public BatchTotals getTotals() { return totals; }
    }
}
