import com.android.tools.smali.dexlib2.AccessFlags;
import com.android.tools.smali.dexlib2.DexFileFactory;
import com.android.tools.smali.dexlib2.Opcode;
import com.android.tools.smali.dexlib2.Opcodes;
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation;
import com.android.tools.smali.dexlib2.builder.instruction.*;
import com.android.tools.smali.dexlib2.iface.*;
import com.android.tools.smali.dexlib2.iface.instruction.*;
import com.android.tools.smali.dexlib2.iface.reference.*;
import com.android.tools.smali.dexlib2.immutable.*;
import com.android.tools.smali.dexlib2.immutable.reference.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/**
 * Adapts only the physical Wi-Fi lifecycle and validation callback in stock services.jar.
 *
 * <p>本工具针对 stock Android（含 MIUI 定制）的 {@code services.jar} 做两处最小补丁：
 * <ul>
 *   <li>{@code SystemServer.startOtherServices} 中的 Wi-Fi feature 字符串替换为
 *       {@code io.a10vm.hardware.wifi.physical}；</li>
 *   <li>{@code ConnectivityService$NetworkMonitorCallbacks.notifyNetworkTested}
 *       在读取 {@code mNetId} 之后插桩，回调 {@code GuestConnectivity.validationResult(int, int)}。</li>
 * </ul>
 *
 * <p><b>调用方责任</b>：本工具不重新签名 {@code services.jar}。stock 平台的系统 jar
 * 通常在 system 分区、签名验证宽松；若目标平台启用了 jar 签名校验，需要调用方自行处理。
 *
 * <p><b>寄存器安全</b>：{@code notifyNetworkTested} 的插入代码使用
 * {@code registerCount - 2} 作为 scratch register。若该寄存器落在参数寄存器区
 * （本工具会静态检测并抛异常），说明 stock 方法签名变化，需要人工重新评估插入策略，
 * 不要静默跳过。
 */
public final class PatchWifiRelay {
    private static int gates, callbacks;

    /**
     * 计算方法的参数寄存器数（含实例方法的隐式 {@code this}）。
     * 用于判断 {@code registerCount - 2} 是否安全落在局部寄存器区。
     */
    private static int parameterRegisters(Method method) {
        int regs = (method.getAccessFlags() & AccessFlags.STATIC.getValue()) != 0 ? 0 : 1;
        for (MethodParameter parameter : method.getParameters()) {
            String type = parameter.getType();
            regs += type.equals("J") || type.equals("D") ? 2 : 1;
        }
        return regs;
    }

    private static Method patch(Method method) {
        String definingClass = method.getDefiningClass();
        String name = method.getName();
        boolean gate = definingClass.equals("Lcom/android/server/SystemServer;")
                && name.equals("startOtherServices");
        boolean callback = definingClass.equals(
                "Lcom/android/server/ConnectivityService$NetworkMonitorCallbacks;")
                && name.equals("notifyNetworkTested");
        if ((!gate && !callback) || method.getImplementation() == null) return method;

        String where = definingClass + "->" + name;
        MutableMethodImplementation code = new MutableMethodImplementation(method.getImplementation());
        boolean changed = false;
        // 缓存视图：getInstructions() 每次调用都构造一个包装 List，循环条件里调用会重复分配。
        List<? extends BuilderInstruction> instructions = code.getInstructions();
        for (int i = 0; i < instructions.size(); i++) {
            Instruction instruction = instructions.get(i);
            if (!(instruction instanceof ReferenceInstruction)) continue;
            Reference reference = ((ReferenceInstruction) instruction).getReference();

            if (gate && reference instanceof StringReference
                    && ((StringReference) reference).getString().equals("android.hardware.wifi")) {
                Opcode op = instruction.getOpcode();
                if (op != Opcode.CONST_STRING && op != Opcode.CONST_STRING_JUMBO) {
                    throw new IllegalStateException(
                            "Unexpected opcode for StringReference: " + op + " in " + where);
                }
                int register = ((OneRegisterInstruction) instruction).getRegisterA();
                ImmutableStringReference replacement =
                        new ImmutableStringReference("io.a10vm.hardware.wifi.physical");
                code.replaceInstruction(i, op == Opcode.CONST_STRING_JUMBO
                        ? new BuilderInstruction31c(Opcode.CONST_STRING_JUMBO, register, replacement)
                        : new BuilderInstruction21c(Opcode.CONST_STRING, register, replacement));
                gates++;
                changed = true;
            } else if (callback && reference instanceof FieldReference
                    && ((FieldReference) reference).getName().equals("mNetId")) {
                if (instruction.getOpcode() != Opcode.IGET) {
                    // mNetId 是 int 字段，正常只应通过 IGET 访问。IGET_WIDE / IGET_OBJECT
                    // 会让插入的 invoke-static 传错类型（long / 对象引用）。
                    throw new IllegalStateException(
                            "mNetId accessed via " + instruction.getOpcode() + " in " + where);
                }
                int netId = ((OneRegisterInstruction) instruction).getRegisterA();
                int scratch = code.getRegisterCount() - 2;
                int paramStart = code.getRegisterCount() - parameterRegisters(method);
                if (scratch >= paramStart) {
                    // scratch 落在参数寄存器区（含 this），MOVE_RESULT 会覆盖参数值。
                    throw new IllegalStateException(
                            "Validation callback scratch overlaps parameters in " + where
                                    + " (scratch=" + scratch + ", paramStart=" + paramStart + ")");
                }
                if (netId > 15 || scratch > 15) {
                    // invoke-static 使用 4-bit 寄存器（35c），超过 15 需要改用 3rc 形式。
                    throw new IllegalStateException(
                            "Validation callback registers exceed 35c range in " + where
                                    + " (netId=" + netId + ", scratch=" + scratch + ")");
                }
                code.addInstruction(i + 1, new BuilderInstruction35c(Opcode.INVOKE_STATIC,
                        2, scratch, netId, 0, 0, 0, new ImmutableMethodReference(
                            "Lio/a10vm/guest/GuestConnectivity;", "validationResult",
                            Arrays.asList("I", "I"), "I")));
                code.addInstruction(i + 2, new BuilderInstruction11x(Opcode.MOVE_RESULT, scratch));
                callbacks++;
                changed = true;
                i += 2;
            }
        }
        return changed ? new ImmutableMethod(method.getDefiningClass(), method.getName(),
                method.getParameters(), method.getReturnType(), method.getAccessFlags(),
                method.getAnnotations(), method.getHiddenApiRestrictions(), code) : method;
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            throw new IllegalArgumentException("Usage: PatchWifiRelay <input.jar> <output.jar>");
        }
        // 计数器在多 DEX 场景下跨 entry 累加；只在入口重置，保证同一 JVM 重跑不会带旧值。
        gates = 0;
        callbacks = 0;

        File input = new File(args[0]);
        Path output = Paths.get(args[1]).toAbsolutePath().normalize();
        Path outputParent = output.getParent();
        if (outputParent == null) {
            throw new IllegalArgumentException("Output must have a parent directory: " + output);
        }
        Files.createDirectories(outputParent);

        // 若输出已存在，禁止原地覆盖输入（跟随符号链接的场景下 toRealPath 会暴露同一文件）。
        if (Files.exists(output) && Files.isSameFile(input.toPath(), output)) {
            throw new IllegalArgumentException("Preserve the original archive");
        }

        MultiDexContainer<?> container = DexFileFactory.loadDexContainer(input, Opcodes.forApi(29));
        Map<String, byte[]> replaced = new HashMap<>();
        for (String entry : container.getDexEntryNames()) {
            DexFile dex = container.getEntry(entry).getDexFile();
            List<ClassDef> classes = new ArrayList<>();
            int before = gates + callbacks;
            for (ClassDef type : dex.getClasses()) {
                List<Method> methods = new ArrayList<>();
                for (Method method : type.getMethods()) methods.add(patch(method));
                classes.add(new ImmutableClassDef(type.getType(), type.getAccessFlags(),
                        type.getSuperclass(), type.getInterfaces(), type.getSourceFile(),
                        type.getAnnotations(), type.getFields(), methods));
            }
            // 仅当本 entry 确实有方法被补丁时才重新写出 DEX；未变化的 entry 保持字节不变。
            if (before != gates + callbacks) {
                Path temporary = Files.createTempFile(outputParent, "wifi-relay-", ".dex");
                try {
                    DexFileFactory.writeDexFile(temporary.toString(),
                            new ImmutableDexFile(dex.getOpcodes(), classes));
                    // 从磁盘重新加载，确保写出的 DEX 可被验证器接受。
                    DexFileFactory.loadDexFile(temporary.toFile(), Opcodes.forApi(29));
                    replaced.put(entry, Files.readAllBytes(temporary));
                } finally {
                    Files.deleteIfExists(temporary);
                }
            }
        }
        if (gates != 1 || callbacks != 1) {
            throw new IllegalStateException(
                    "Stock Wi-Fi relay anchors: gates=" + gates + " callbacks=" + callbacks);
        }

        // 写入同目录临时文件，校验后原子替换 output。
        Path outputTemp = Files.createTempFile(outputParent, "wifi-relay-out-", ".jar");
        try {
            writeArchive(input, outputTemp, replaced);
            verifyArchive(input, outputTemp, replaced);
            try {
                Files.move(outputTemp, output,
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(outputTemp, output, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(outputTemp);
        }
        System.out.println("wifi_relay_service_gates=" + gates
                + " validation_callbacks=" + callbacks);
    }

    private static void writeArchive(File input, Path output, Map<String, byte[]> replaced)
            throws IOException {
        try (ZipFile zip = new ZipFile(input);
             ZipOutputStream stream = new ZipOutputStream(Files.newOutputStream(output))) {
            byte[] buffer = new byte[8192];
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry source = entries.nextElement();
                byte[] bytes = replaced.get(source.getName());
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
                if (bytes == null) {
                    // 未修改的条目保留 method（含 STORED），并补齐 STORED 需要的 size/crc。
                    destination.setMethod(source.getMethod());
                    if (source.getMethod() == ZipEntry.STORED) {
                        destination.setSize(source.getSize());
                        destination.setCompressedSize(source.getSize());
                        destination.setCrc(source.getCrc());
                    }
                }
                // 被替换的 DEX 条目走 JDK 默认 DEFLATED（新字节的 CRC/大小未知）。
                stream.putNextEntry(destination);
                if (bytes != null) {
                    stream.write(bytes);
                } else try (InputStream data = zip.getInputStream(source)) {
                    int count;
                    while ((count = data.read(buffer)) >= 0) stream.write(buffer, 0, count);
                }
                stream.closeEntry();
            }
        }
    }

    private static void verifyArchive(File input, Path output, Map<String, byte[]> replaced)
            throws IOException {
        try (ZipFile source = new ZipFile(input);
             ZipFile derived = new ZipFile(output.toFile())) {
            if (source.size() != derived.size()) {
                throw new AssertionError("Archive entry count changed: "
                        + source.size() + " -> " + derived.size());
            }
            Enumeration<? extends ZipEntry> entries = source.entries();
            while (entries.hasMoreElements()) {
                String name = entries.nextElement().getName();
                if (replaced.containsKey(name)) continue;
                if (!Arrays.equals(bytes(source, name), bytes(derived, name))) {
                    throw new AssertionError("Non-target entry changed: " + name);
                }
            }
            // 被替换的 DEX 条目必须仍能作为 DEX 解析。
            for (String name : replaced.keySet()) {
                if (derived.getEntry(name) == null) {
                    throw new AssertionError("Replaced entry missing: " + name);
                }
                byte[] bytes = bytes(derived, name);
                Path probe = Files.createTempFile("wifi-relay-verify-", ".dex");
                try {
                    Files.write(probe, bytes);
                    DexFileFactory.loadDexFile(probe.toFile(), Opcodes.forApi(29));
                } finally {
                    Files.deleteIfExists(probe);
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
