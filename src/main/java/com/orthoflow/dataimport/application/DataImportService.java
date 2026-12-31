package com.orthoflow.dataimport.application;

import com.orthoflow.audit.application.service.AuditCategory;
import com.orthoflow.audit.application.service.AuditLog;
import com.orthoflow.auth.domain.model.Permission;
import com.orthoflow.common.events.LiveEventPublisher;

import com.orthoflow.common.exception.NotFoundException;
import com.orthoflow.common.security.AuthenticatedUser;
import com.orthoflow.common.security.CurrentUserProvider;
import com.orthoflow.common.tenancy.PracticeZone;
import com.orthoflow.dataimport.application.Draft.Status;
import com.orthoflow.dataimport.application.Draft.Written;
import com.orthoflow.dataimport.application.ImportViews.Check;
import com.orthoflow.dataimport.application.ImportViews.CheckedLine;
import com.orthoflow.dataimport.application.ImportViews.Counts;
import com.orthoflow.dataimport.application.ImportViews.Field;
import com.orthoflow.dataimport.application.ImportViews.FileColumn;
import com.orthoflow.dataimport.application.ImportViews.Job;
import com.orthoflow.dataimport.application.ImportViews.JobStatus;
import com.orthoflow.dataimport.application.ImportViews.KindInfo;
import com.orthoflow.dataimport.application.ImportViews.Message;
import com.orthoflow.dataimport.application.ImportViews.SheetInfo;
import com.orthoflow.dataimport.application.Recognizer.Found;
import com.orthoflow.dataimport.application.Recognizer.Recognition;
import com.orthoflow.dataimport.application.files.FileTables;
import com.orthoflow.dataimport.application.files.Sheet;
import com.orthoflow.dataimport.application.files.Sheet.Line;
import jakarta.persistence.EntityManager;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

/**
 * Brings a clinic's lists in from its files. Nothing is kept between the check and the import: the screen sends
 * the file again with what the person chose, so a file full of patients never rests on the server.
 */
@Slf4j
@Service
public class DataImportService {

    /** A job that has said nothing for this long lost its server (a restart in the middle). */
    private static final String STALE = "interval '2 minutes'";
    private static final int SHOWN_PROBLEMS = 300;
    private static final int SHOWN_WARNINGS = 150;
    private static final int SHOWN_OTHERS = 60;
    private static final Set<String> NOT_LISTS = Set.of("aide", "help", "مساعده");

    private final Map<ImportKind, KindImporter> importers = new EnumMap<>(ImportKind.class);
    private final Recognizer recognizer;
    private final CurrentUserProvider currentUser;
    private final PracticeZone zones;
    private final JdbcTemplate jdbc;
    private final EntityManager entities;
    private final TransactionTemplate tx;
    private final LiveEventPublisher liveEvents;
    private final AuditLog audit;
    private final ImportUndo undo;
    private final ExecutorService runs = Executors.newVirtualThreadPerTaskExecutor();

    public DataImportService(List<KindImporter> importers, CurrentUserProvider currentUser, PracticeZone zones, JdbcTemplate jdbc, EntityManager entities,
                             PlatformTransactionManager transactions, LiveEventPublisher liveEvents, AuditLog audit, ImportUndo undo) {
        importers.forEach(i -> this.importers.put(i.kind(), i));
        this.recognizer = new Recognizer(importers.stream().collect(Collectors.toMap(KindImporter::kind, KindImporter::columns)));
        this.currentUser = currentUser;
        this.zones = zones;
        this.jdbc = jdbc;
        this.entities = entities;
        this.tx = new TransactionTemplate(transactions);
        this.liveEvents = liveEvents;
        this.audit = audit;
        this.undo = undo;
    }

    public List<KindInfo> kinds(String lang) {
        return Arrays.stream(ImportKind.values()).map(importers::get).map(i -> new KindInfo(i.kind(), i.allowed(), fields(i, lang))).toList();
    }

    KindImporter importer(ImportKind kind) {
        return importers.get(kind);
    }

    private static List<Field> fields(KindImporter importer, String lang) {
        Set<String> reserved = importer.reserved();
        return importer.columns().stream().filter(c -> !reserved.contains(c.key())).map(c -> new Field(c.key(), c.label(lang), c.required())).toList();
    }

    // ── Reading ──

    /** A file read, recognised and settled against the clinic's records. */
    record Reading(List<Sheet> sheets, int sheet, Recognition found, KindImporter importer, List<Draft> drafts) {
    }

    Reading read(String fileName, byte[] bytes, ImportOptions options) {
        AuthenticatedUser user = currentUser.require();
        List<Sheet> sheets = FileTables.read(fileName, bytes, zones.of(user.practiceId()));
        Integer asked = options.sheet();
        int sheet = 0;
        Recognition found = null;
        for (int i = 0; i < sheets.size(); i++) {
            if (asked != null && asked < sheets.size() && asked != i) continue;
            if (asked == null && sheets.size() > 1 && NOT_LISTS.contains(Column.norm(sheets.get(i).name()))) continue;
            Recognition r = recognizer.recognize(sheets.get(i), fileName + " " + sheets.get(i).name(), options.kind(), options.mapping());
            if (found == null || (found.data().isEmpty() && !r.data().isEmpty()) || (!r.data().isEmpty() && r.score() > found.score())) {
                found = r;
                sheet = i;
            }
        }
        if (found == null || found.data().isEmpty()) throw new ImportException("noLines");
        if (found.data().size() > FileTables.MAX_ROWS) {
            throw new ImportException("tooManyRows", sheets.get(sheet).lines().size() > FileTables.MAX_ROWS + 50 ? "> " + FileTables.MAX_ROWS : found.data().size(), FileTables.MAX_ROWS);
        }
        KindImporter importer = importers.get(found.kind());
        if (!importer.allowed()) {
            if (options.kind() != null || found.sure()) throw new ImportException("notAllowed");
            // A guess this person has no right to is no use to them: read it as patients, the usual list.
            if (found.kind() != ImportKind.PATIENTS && importers.get(ImportKind.PATIENTS).allowed()) {
                return read(fileName, bytes, new ImportOptions(ImportKind.PATIENTS, sheet, null, options.corrections(), options.removed(), options.swapNames(),
                        options.createPatients(), options.updateExisting()));
            }
            throw new ImportException("notAllowed");
        }

        List<Draft> drafts = found.data().stream().map(l -> draft(l, options)).toList();
        final Recognition recognised = found;
        Set<String> american = recognised.columns().stream().filter(c -> c.key() != null && Set.of("date", "dateTime", "dateOfBirth").contains(c.key()))
                .filter(c -> Values.monthFirst(recognised.data().stream().map(l -> l.cell(c.index())).toList())).map(Found::key).collect(Collectors.toSet());
        boolean firstNameFirst = recognised.columns().stream().filter(c -> "fullName".equals(c.key()) || "patient".equals(c.key()))
                .anyMatch(c -> Column.norm(c.title()).matches("(prenom|first|full|display|contact|name|الاسم الشخصي|الاسم الكامل).*"));
        Map<Integer, String> keys = new HashMap<>();
        recognised.columns().stream().filter(c -> c.key() != null).forEach(c -> keys.put(c.index(), c.key()));
        List<Draft> kept = new ArrayList<>();
        for (Draft d : drafts) {
            fill(d, keys, options);
            if (options.removed().contains(d.number())) d.set(Status.REMOVED);
            else kept.add(d);
        }
        importer.prepare(kept, new KindImporter.Context(user.practiceId(), user.id(), zones.of(user.practiceId()), options, firstNameFirst, american));
        return new Reading(sheets, sheet, recognised, importer, drafts);
    }

    private static Draft draft(Line line, ImportOptions options) {
        return new Draft(line, new LinkedHashMap<>());
    }

    /** The line's cells under their fields, two columns for one field joined, and what the person typed over them. */
    private static void fill(Draft d, Map<Integer, String> keys, ImportOptions options) {
        keys.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(e -> {
            String cell = d.line().cell(e.getKey());
            if (!cell.isBlank()) d.raw().merge(e.getValue(), cell, (a, b) -> a + " / " + b);
        });
        options.corrections().getOrDefault(d.number(), Map.of()).forEach((key, value) -> {
            if (value == null || value.isBlank()) d.raw().remove(key);
            else d.raw().put(key, value.strip());
        });
    }

    // ── The check ──

    public Check check(String fileName, byte[] bytes, ImportOptions options, String lang) {
        Reading r = read(fileName, bytes, options);
        Set<String> reserved = r.importer().reserved();
        List<FileColumn> columns = r.found().columns().stream().map(c -> new FileColumn(c.index(), c.title(),
                r.found().data().stream().map(l -> l.cell(c.index())).filter(v -> !v.isBlank()).distinct().limit(3).map(v -> Values.cut(v, 60)).toList(),
                c.key(), c.guessed(), c.key() != null && reserved.contains(c.key()))).toList();

        List<Draft> drafts = r.drafts().stream().filter(d -> d.status() != Status.HEADING).toList();
        Map<Status, Integer> n = new EnumMap<>(Status.class);
        drafts.forEach(d -> n.merge(d.status(), 1, Integer::sum));
        int warnings = (int) drafts.stream().filter(d -> d.status() == Status.READY && !d.issues().isEmpty()).count();
        Counts counts = new Counts(drafts.size(), n.getOrDefault(Status.READY, 0), n.getOrDefault(Status.UPDATE, 0), n.getOrDefault(Status.EXISTS, 0),
                n.getOrDefault(Status.PROBLEM, 0), n.getOrDefault(Status.REMOVED, 0), warnings);

        List<CheckedLine> lines = new ArrayList<>();
        shown(lines, drafts, SHOWN_PROBLEMS, d -> d.status() == Status.PROBLEM, lang);
        shown(lines, drafts, SHOWN_WARNINGS, d -> d.status() == Status.READY && !d.issues().isEmpty(), lang);
        shown(lines, drafts, SHOWN_OTHERS, d -> d.status() == Status.READY && d.issues().isEmpty(), lang);
        shown(lines, drafts, SHOWN_WARNINGS, d -> d.status() == Status.UPDATE, lang);
        shown(lines, drafts, SHOWN_WARNINGS, d -> d.status() == Status.EXISTS, lang);
        shown(lines, drafts, SHOWN_OTHERS, d -> d.status() == Status.REMOVED, lang);

        List<SheetInfo> sheets = new ArrayList<>();
        for (int i = 0; i < r.sheets().size(); i++) sheets.add(new SheetInfo(i, r.sheets().get(i).name(), r.sheets().get(i).lines().size()));
        return new Check(r.found().kind(), r.found().sure(), r.found().titled(), r.sheet(), sheets, columns, fields(r.importer(), lang), counts,
                with(drafts, "patientNotFound"), with(drafts, "priceDiffers"), lines);
    }

    private static int with(List<Draft> drafts, String code) {
        return (int) drafts.stream().filter(d -> d.issues().stream().anyMatch(i -> i.code().equals(code))).count();
    }

    private static void shown(List<CheckedLine> lines, List<Draft> drafts, int limit, java.util.function.Predicate<Draft> which, String lang) {
        drafts.stream().filter(which).limit(limit).forEach(d -> lines.add(new CheckedLine(d.number(), d.status(), d.shown(), d.raw(),
                d.issues().stream().map(i -> new Message(i.field(), i.blocking(), ImportText.of(lang, i.code(), i.args()))).toList())));
    }

    // ── The import ──

    public Job start(String fileName, byte[] bytes, ImportOptions options) {
        AuthenticatedUser user = currentUser.require();
        interruptStale(user.practiceId());
        Reading r = read(fileName, bytes, options);
        List<Draft> todo = r.drafts().stream().filter(d -> d.status() == Status.READY || d.status() == Status.UPDATE).toList();
        if (todo.isEmpty()) throw new ImportException("nothingToImport");
        int existing = (int) r.drafts().stream().filter(d -> d.status() == Status.EXISTS).count();
        int leftOut = (int) r.drafts().stream().filter(d -> d.status() == Status.PROBLEM || d.status() == Status.REMOVED).count();

        UUID id = UUID.randomUUID();
        try {
            jdbc.update("""
                    INSERT INTO data_import (id, practice_id, kind, file_name, status, total, existing, left_out, started_by)
                    VALUES (?, ?, ?, ?, 'RUNNING', ?, ?, ?, ?)""", id, user.practiceId(), r.importer().kind().name(), Values.cut(fileName, 255), todo.size(),
                    existing, leftOut, user.id());
        } catch (DuplicateKeyException e) {
            throw new ImportException("running");
        }
        Authentication who = SecurityContextHolder.getContext().getAuthentication();
        runs.submit(() -> {
            SecurityContext context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(who);
            SecurityContextHolder.setContext(context);
            try {
                run(id, user, r.importer().kind(), todo);
            } catch (RuntimeException e) {
                // The rows already added stay, listed under the job; the job shows as interrupted once it is stale.
                log.error("Import {} stopped: {}", id, e.getClass().getSimpleName());
            } finally {
                SecurityContextHolder.clearContext();
            }
        });
        return job(id);
    }

    private void run(UUID id, AuthenticatedUser user, ImportKind kind, List<Draft> todo) {
        int created = 0, updated = 0;
        List<Integer> failed = new ArrayList<>();
        long told = System.currentTimeMillis();
        for (Draft d : todo) {
            try {
                tx.executeWithoutResult(t -> record(id, user.practiceId(), d.number(), d.action().run()));
                if (d.status() == Status.UPDATE) updated++;
                else created++;
            } catch (RuntimeException e) {
                d.failed();
                failed.add(d.number());
                log.warn("Import {}: line {} not saved ({})", id, d.number(), e.getClass().getSimpleName());
            }
            if (System.currentTimeMillis() - told > 700) {
                told = System.currentTimeMillis();
                if (progress(id, created, updated, failed, false) == 0) return;
            }
        }
        progress(id, created, updated, failed, true);
        switch (kind) {
            case PATIENTS -> liveEvents.publish(user.practiceId(), "patient", null);
            case APPOINTMENTS -> liveEvents.publish(user.practiceId(), "appointment", null);
            default -> {
            }
        }
        audit(user, "DATA_IMPORTED", id, Map.of("kind", kind.name(), "created", created, "updated", updated, "failed", failed.size()));
    }

    /** What was written, with the state it was left in: undoing touches only what is still in that state. */
    private void record(UUID importId, UUID practiceId, int line, List<Written> written) {
        entities.flush();
        for (Written w : written) {
            jdbc.update("INSERT INTO data_import_record (import_id, practice_id, entity_type, entity_id, line, created, previous_value, record_stamp)"
                            + " VALUES (?, ?, ?, ?, ?, ?, ?, (SELECT updated_at FROM " + ImportUndo.table(w.type()) + " WHERE id = ?))",
                    importId, practiceId, w.type().name(), w.id(), line, w.created(), w.previous(), w.id());
        }
    }

    private int progress(UUID id, int created, int updated, List<Integer> failed, boolean done) {
        return jdbc.update("""
                UPDATE data_import SET created = ?, updated = ?, failed = ?, failed_lines = ?, heartbeat_at = now(),
                       status = CASE WHEN ? THEN 'DONE' ELSE status END, finished_at = CASE WHEN ? THEN now() END
                WHERE id = ? AND status = 'RUNNING'""", ps -> {
            ps.setInt(1, created);
            ps.setInt(2, updated);
            ps.setInt(3, failed.size());
            ps.setArray(4, ps.getConnection().createArrayOf("integer", failed.stream().limit(500).toArray()));
            ps.setBoolean(5, done);
            ps.setBoolean(6, done);
            ps.setObject(7, id);
        });
    }

    /** What the job had recorded when its server went is counted from its records. */
    private void interruptStale(UUID practiceId) {
        jdbc.update("UPDATE data_import i SET status = 'INTERRUPTED', finished_at = heartbeat_at,"
                + " created = (SELECT count(DISTINCT line) FROM data_import_record r WHERE r.import_id = i.id AND r.created),"
                + " updated = (SELECT count(DISTINCT line) FROM data_import_record r WHERE r.import_id = i.id AND NOT r.created)"
                + " WHERE practice_id = ? AND status = 'RUNNING' AND heartbeat_at < now() - " + STALE, practiceId);
    }

    private void audit(AuthenticatedUser user, String action, UUID id, Map<String, Object> detail) {
        audit.record(AuditLog.Event.builder().category(AuditCategory.DATA_RIGHTS).action(action).practiceId(user.practiceId()).actorId(user.id()).actorLabel(user.email())
                .targetType("data_import").targetId(id).detail(detail).build());
    }

    // ── What was imported ──

    private static final String SELECT = """
            SELECT i.*, u.first_name || ' ' || u.last_name AS person FROM data_import i LEFT JOIN users u ON u.id = i.started_by
            WHERE i.practice_id = ?""";

    public List<Job> list() {
        UUID practiceId = currentUser.requirePracticeId();
        interruptStale(practiceId);
        return jdbc.query(SELECT + " ORDER BY i.started_at DESC LIMIT 50", (rs, n) -> job(rs), practiceId);
    }

    public Job job(UUID id) {
        UUID practiceId = currentUser.requirePracticeId();
        interruptStale(practiceId);
        return jdbc.query(SELECT + " AND i.id = ?", (rs, n) -> job(rs), practiceId, id).stream().findFirst()
                .orElseThrow(() -> new NotFoundException("Import not found"));
    }

    private Job job(ResultSet rs) throws SQLException {
        JobStatus status = JobStatus.valueOf(rs.getString("status"));
        Array failed = rs.getArray("failed_lines");
        boolean undoable = (status == JobStatus.DONE || status == JobStatus.INTERRUPTED) && rs.getInt("created") + rs.getInt("updated") > 0
                && mayUndo(rs.getObject("started_by", UUID.class));
        return new Job(rs.getObject("id", UUID.class), ImportKind.valueOf(rs.getString("kind")), rs.getString("file_name"), status, rs.getInt("total"),
                rs.getInt("created"), rs.getInt("updated"), rs.getInt("existing"), rs.getInt("left_out"), rs.getInt("failed"),
                List.of((Integer[]) failed.getArray()), rs.getString("person"), rs.getObject("started_at", OffsetDateTime.class),
                rs.getObject("finished_at", OffsetDateTime.class), rs.getObject("undone_at", OffsetDateTime.class), rs.getObject("undone_removed", Integer.class),
                rs.getObject("undone_kept", Integer.class), undoable);
    }

    private boolean mayUndo(UUID startedBy) {
        AuthenticatedUser user = currentUser.require();
        return user.id().equals(startedBy) || user.role().equals("ADMIN") || currentUser.hasAuthority(Permission.PATIENT_DELETE.name());
    }

    public Job undo(UUID id) {
        AuthenticatedUser user = currentUser.require();
        Job job = job(id);
        if (job.status() != JobStatus.DONE && job.status() != JobStatus.INTERRUPTED) throw new ImportException("cannotUndo");
        if (!job.undoable()) throw new ImportException("undoOthers");
        if (!importers.get(job.kind()).allowed()) throw new ImportException("notAllowed");
        ImportUndo.Outcome outcome = tx.execute(t -> {
            // Taken first, so two clicks undo it once.
            if (jdbc.update("UPDATE data_import SET status = 'UNDONE', undone_by = ?, undone_at = now() WHERE id = ? AND status IN ('DONE', 'INTERRUPTED')",
                    user.id(), id) == 0) throw new ImportException("cannotUndo");
            ImportUndo.Outcome o = undo.undo(id, user.practiceId());
            jdbc.update("UPDATE data_import SET undone_removed = ?, undone_kept = ? WHERE id = ?", o.removed(), o.kept(), id);
            return o;
        });
        if (job.kind() == ImportKind.PATIENTS || job.kind() == ImportKind.APPOINTMENTS) {
            liveEvents.publish(user.practiceId(), "appointment", null);
            liveEvents.publish(user.practiceId(), "patient", null);
        }
        audit(user, "DATA_IMPORT_UNDONE", id, Map.of("kind", job.kind().name(), "removed", outcome.removed(), "kept", outcome.kept()));
        return job(id);
    }
}
