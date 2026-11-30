import com.android.tools.smali.dexlib2.DexFileFactory;
import com.android.tools.smali.dexlib2.Opcodes;
import com.android.tools.smali.dexlib2.iface.DexFile;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/**
 * 重写 ZIP / APK 归档中的 DEX 条目。
 *
 * <p><b>Transform 契约</b>：{@link Transform#apply} 返回同一个实例表示"未修改"，
 * 跳过该条目；返回不同实例表示"替换"；返回 {@code null} 视为契约违约，
 * 立即抛 {@link NullPointerException}，消息中带条目名。
 *
 * <p><b>调用方责任</b>（本类不处理，也无法处理）：
 * <ul>
 *   <li><b>重签名</b>：任何 DEX 改写都会使 JAR 签名（META-INF）与
 *       APK Signature Scheme v2/v3 失效。输出必须由调用方重新签名。</li>
 *   <li><b>重新对齐</b>：尽管每个 entry 的 method / extra / comment / 时间戳会被保留，
 *       APK Signing Block 本身不会随 ZIP 重写保留，签名后需重新 zipalign 或由
 *       apksigner 自动对齐。</li>
 *   <li><b>Opcode 选择</b>：默认使用 {@link Opcodes#forApi(int) forApi(29)}。
 *       若目标 APK 需要更新的 opcode 集，请调用 {@link #rewriteWithOpcodes}。</li>
 * </ul>
 */
final class DexArchive {
    interface Transform { DexFile apply(DexFile dex) throws Exception; }

    /** {@link #rewrite} 默认使用的 opcode 集（API 29）。 */
    private static final int DEFAULT_API = 29;

    /**
     * 按 API 29 的 opcode 集重写 {@code input} 中的 DEX 条目，写入 {@code output}。
     *
     * <p>写入是全有或全无：输出先写临时文件，校验通过后原子替换 {@code output}。
     * 中途失败不会污染 {@code output} 已有的内容。
     */
    static void rewrite(Path input, Path output, Transform transform, Runnable verify) throws Exception {
        rewriteWithOpcodes(input, output, transform, verify, Opcodes.forApi(DEFAULT_API));
    }

    /**
     * 与 {@link #rewrite} 相同，但由调用方指定 opcode 集。默认实现委托到这里。
     */
    static void rewriteWithOpcodes(Path input, Path output, Transform transform,
                                   Runnable verify, Opcodes opcodes) throws Exception {
        Objects.requireNonNull(input, "input");
        Objects.requireNonNull(output, "output");
        Objects.requireNonNull(transform, "transform");
        Objects.requireNonNull(verify, "verify");
        Objects.requireNonNull(opcodes, "opcodes");

        Path inputAbs = input.toRealPath();
        Path outputAbs = output.toAbsolutePath().normalize();

        // 若输出已存在，用 isSameFile 判断是否与输入同一文件（会解析两侧符号链接）。
        // 若输出尚不存在，退回路径比较——这时不存在"跟随符号链接覆盖输入"的风险。
        if (Files.exists(outputAbs)
                ? Files.isSameFile(inputAbs, outputAbs)
                : inputAbs.equals(outputAbs)) {
            throw new IllegalArgumentException("Preserve the original archive");
        }

        Path outputParent = outputAbs.getParent();
        if (outputParent == null) {
            throw new IllegalArgumentException("Output must have a parent directory: " + output);
        }
        Files.createDirectories(outputParent);

        // 先在内存里准备好所有替换字节；此时磁盘上不产生任何 output。
        Map<String, byte[]> replacements = new HashMap<>();
        com.android.tools.smali.dexlib2.iface.MultiDexContainer<?> container =
                DexFileFactory.loadDexContainer(input.toFile(), opcodes);
        for (String name : container.getDexEntryNames()) {
            DexFile source = container.getEntry(name).getDexFile();
            DexFile changed = transform.apply(source);
            Objects.requireNonNull(changed, "Transform returned null for " + name);
            if (changed == source) continue;
            Path temporary = Files.createTempFile(outputParent, "dex-adapter-", ".dex");
            try {
                DexFileFactory.writeDexFile(temporary.toString(), changed);
                // 从磁盘重新加载，确保写出的 DEX 可被再次解析。
                DexFileFactory.loadDexFile(temporary.toFile(), opcodes);
                replacements.put(name, Files.readAllBytes(temporary));
            } finally {
                Files.deleteIfExists(temporary);
            }
        }

        // 允许调用方在落盘之前对 transform 结果做断言。
        verify.run();

        // 写入同目录临时文件，校验后再原子替换 output。
        Path outputTemp = Files.createTempFile(outputParent, "dex-output-", ".zip");
        try {
            writeArchive(inputAbs, outputTemp, replacements);
            verifyWrittenArchive(inputAbs, outputTemp, replacements);
            try {
                Files.move(outputTemp, outputAbs,
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                // 文件系统不支持原子 rename，降级为普通替换。
                Files.move(outputTemp, outputAbs, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(outputTemp);
        }
    }

    private static void writeArchive(Path input, Path output, Map<String, byte[]> replacements)
            throws IOException {
        try (ZipFile zip = new ZipFile(input.toFile());
             ZipOutputStream stream = new ZipOutputStream(Files.newOutputStream(output))) {
            byte[] buffer = new byte[8192];
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry source = entries.nextElement();
                byte[] replacement = replacements.get(source.getName());
                ZipEntry destination = replacement != null
                        ? copyMetadataWithoutMethod(source)   // 新 DEX 强制 DEFLATED
                        : copyMetadata(source);
                if (replacement == null && source.getMethod() == ZipEntry.STORED) {
                    // ZipOutputStream 要求 STORED 条目在 putNextEntry 前显式提供 size/crc。
                    destination.setSize(source.getSize());
                    destination.setCompressedSize(source.getSize());
                    destination.setCrc(source.getCrc());
                }
                stream.putNextEntry(destination);
                if (replacement != null) {
                    stream.write(replacement);
                } else try (InputStream data = zip.getInputStream(source)) {
                    int count;
                    while ((count = data.read(buffer)) >= 0) stream.write(buffer, 0, count);
                }
                stream.closeEntry();
            }
        }
    }

    /** 保留 method、extra、comment 与时间戳。 */
    private static ZipEntry copyMetadata(ZipEntry source) {
        ZipEntry destination = copyMetadataWithoutMethod(source);
        destination.setMethod(source.getMethod());
        return destination;
    }

    /**
     * 同上但不复制 method——{@link ZipOutputStream} 默认 DEFLATED，适用于替换后的
     * DEX 条目，其新字节的 CRC/大小无法提前得知。
     */
    private static ZipEntry copyMetadataWithoutMethod(ZipEntry source) {
        ZipEntry destination = new ZipEntry(source.getName());
        destination.setTime(source.getTime());
        destination.setComment(source.getComment());
        byte[] extra = source.getExtra();
        if (extra != null) destination.setExtra(extra);
        if (source.getLastModifiedTime() != null)
            destination.setLastModifiedTime(source.getLastModifiedTime());
        if (source.getCreationTime() != null)
            destination.setCreationTime(source.getCreationTime());
        if (source.getLastAccessTime() != null)
            destination.setLastAccessTime(source.getLastAccessTime());
        return destination;
    }

    private static void verifyWrittenArchive(Path input, Path output, Map<String, byte[]> replacements)
            throws IOException {
        try (ZipFile source = new ZipFile(input.toFile());
             ZipFile derived = new ZipFile(output.toFile())) {
            if (source.size() != derived.size()) {
                throw new AssertionError("Archive entry count changed");
            }

            Set<String> sourceNames = new LinkedHashSet<>();
            Enumeration<? extends ZipEntry> sourceEntries = source.entries();
            while (sourceEntries.hasMoreElements()) {
                sourceNames.add(sourceEntries.nextElement().getName());
            }

            Set<String> derivedNames = new LinkedHashSet<>();
            Enumeration<? extends ZipEntry> derivedEntries = derived.entries();
            while (derivedEntries.hasMoreElements()) {
                derivedNames.add(derivedEntries.nextElement().getName());
            }

            if (!sourceNames.equals(derivedNames)) {
                Set<String> diff = new LinkedHashSet<>(sourceNames);
                diff.removeAll(derivedNames);
                Set<String> other = new LinkedHashSet<>(derivedNames);
                other.removeAll(sourceNames);
                diff.addAll(other);
                throw new AssertionError("Archive entry names changed: " + diff);
            }

            for (String name : sourceNames) {
                if (replacements.containsKey(name)) continue;
                if (!Arrays.equals(bytes(source, name), bytes(derived, name))) {
                    throw new AssertionError("Non-target entry changed: " + name);
                }
            }
        }
    }

    private static byte[] bytes(ZipFile zip, String name) throws IOException {
        ZipEntry entry = Objects.requireNonNull(zip.getEntry(name), "Missing entry: " + name);
        try (InputStream input = zip.getInputStream(entry);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) >= 0) output.write(buffer, 0, count);
            return output.toByteArray();
        }
    }
}
