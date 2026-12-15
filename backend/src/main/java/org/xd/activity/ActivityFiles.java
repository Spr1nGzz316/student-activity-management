package org.xd.activity;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.xd.activity.ActivityProblem.*;

@Service
class ActivityFiles {
    private static final Logger log = LoggerFactory.getLogger(ActivityFiles.class);
    private final ActivityMapper mapper;
    private final Path directory;

    ActivityFiles(ActivityMapper mapper, @Value("${app.upload-dir:./uploads}") String directory) {
        this.mapper = mapper;
        this.directory = Path.of(directory).toAbsolutePath().normalize();
    }

    void save(long id, List<Long> removals, List<MultipartFile> additions) {
        if (removals.isEmpty() && additions.isEmpty()) return;
        Set<Long> removed = new HashSet<>(removals);
        List<Activity.Attachment> current = mapper.attachments(id);
        if (!current.stream().map(Activity.Attachment::id).toList().containsAll(removed)) {
            throw conflict("附件已变化，请重新打开活动后再编辑");
        }
        if (current.size() - removed.size() + additions.size() > 4) {
            throw invalid("每场活动最多保留 4 个附件");
        }
        for (long fileId : removed) {
            Path old = path(mapper.fileKey(id, fileId));
            mapper.detach(id, fileId);
            // 数据库提交后才删除旧文件。若事务回滚，旧链接仍可用。
            deleteAfter(old, TransactionSynchronization.STATUS_COMMITTED);
        }
        for (MultipartFile file : additions) {
            String name = file.getOriginalFilename();
            if (name == null || name.isBlank() || name.length() > 255 || name.contains("/")
                    || name.contains("\\") || name.chars().anyMatch(Character::isISOControl)) {
                throw invalid("请检查附件名称");
            }
            if (file.isEmpty() || file.getSize() > 5 * 1024 * 1024) {
                throw invalid("附件不能为空，单个文件不能超过 5 MB");
            }
            String key = UUID.randomUUID().toString();
            Path target = path(key);
            try (var input = file.getInputStream()) {
                byte[] header = input.readNBytes(8);
                if (!recognized(name.toLowerCase(Locale.ROOT), header)) {
                    throw invalid("附件仅支持 PDF、JPG 或 PNG，请检查文件格式");
                }
                Files.createDirectories(directory);
                try (var output = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW)) {
                    deleteAfter(target, TransactionSynchronization.STATUS_ROLLED_BACK);
                    output.write(header);
                    input.transferTo(output);
                }
                mapper.attach(id, name, key);
            } catch (IOException e) {
                log.error("Cannot store attachment for activity {}", id, e);
                throw new ActivityProblem(HttpStatus.INTERNAL_SERVER_ERROR, "附件保存失败，请稍后重试");
            }
        }
    }

    private static boolean recognized(String name, byte[] head) {
        if (head.length != 8) return false;
        if (name.endsWith(".pdf")) return new String(head, 0, 5, UTF_8).equals("%PDF-");
        if (name.endsWith(".png")) return HexFormat.of().formatHex(head).equals("89504e470d0a1a0a");
        return (name.endsWith(".jpg") || name.endsWith(".jpeg"))
                && head[0] == (byte)0xff && head[1] == (byte)0xd8 && head[2] == (byte)0xff;
    }

    private Path path(String key) {
        if (key == null || !key.matches("[a-f0-9-]{36}")) throw unavailable();
        return directory.resolve(key);
    }

    private ActivityProblem unavailable() {
        return new ActivityProblem(HttpStatus.NOT_FOUND, "附件不存在或已移除");
    }

    private void deleteAfter(Path file, int outcome) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != outcome) return;
                try {
                    Files.deleteIfExists(file);
                } catch (IOException ex) {
                    log.warn("Could not clean up {}", file, ex);
                }
            }
        });
    }

    ResponseEntity<FileSystemResource> download(Activity.Detail detail, long fileId) {
        var file = detail.attachments().stream().filter(a -> a.id() == fileId)
                .findFirst().orElseThrow(this::unavailable);
        Path target = path(mapper.fileKey(detail.activity().id(), fileId));
        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) throw unavailable();
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(file.name(), UTF_8).build().toString())
                .body(new FileSystemResource(target));
    }
}
