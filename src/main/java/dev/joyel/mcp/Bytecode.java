package dev.joyel.mcp;

import com.google.gson.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import java.util.*;
import static dev.joyel.mcp.Protocol.*;

final class Bytecode {
    // JVM opcode order. ASM normalizes compact local-variable opcodes and wide encodings.
    private static final String[] OPS = ("""
        nop aconst_null iconst_m1 iconst_0 iconst_1 iconst_2 iconst_3 iconst_4 iconst_5 lconst_0
        lconst_1 fconst_0 fconst_1 fconst_2 dconst_0 dconst_1 bipush sipush ldc ldc_w
        ldc2_w iload lload fload dload aload iload_0 iload_1 iload_2 iload_3
        lload_0 lload_1 lload_2 lload_3 fload_0 fload_1 fload_2 fload_3 dload_0 dload_1
        dload_2 dload_3 aload_0 aload_1 aload_2 aload_3 iaload laload faload daload
        aaload baload caload saload istore lstore fstore dstore astore istore_0
        istore_1 istore_2 istore_3 lstore_0 lstore_1 lstore_2 lstore_3 fstore_0 fstore_1 fstore_2
        fstore_3 dstore_0 dstore_1 dstore_2 dstore_3 astore_0 astore_1 astore_2 astore_3 iastore
        lastore fastore dastore aastore bastore castore sastore pop pop2 dup
        dup_x1 dup_x2 dup2 dup2_x1 dup2_x2 swap iadd ladd fadd dadd
        isub lsub fsub dsub imul lmul fmul dmul idiv ldiv
        fdiv ddiv irem lrem frem drem ineg lneg fneg dneg
        ishl lshl ishr lshr iushr lushr iand land ior lor
        ixor lxor iinc i2l i2f i2d l2i l2f l2d f2i
        f2l f2d d2i d2l d2f i2b i2c i2s lcmp fcmpl
        fcmpg dcmpl dcmpg ifeq ifne iflt ifge ifgt ifle if_icmpeq
        if_icmpne if_icmplt if_icmpge if_icmpgt if_icmple if_acmpeq if_acmpne goto jsr ret
        tableswitch lookupswitch ireturn lreturn freturn dreturn areturn return getstatic putstatic
        getfield putfield invokevirtual invokespecial invokestatic invokeinterface invokedynamic new newarray anewarray
        arraylength athrow checkcast instanceof monitorenter monitorexit wide multianewarray ifnull ifnonnull
        goto_w jsr_w
        """).trim().toUpperCase(Locale.ROOT).split("\\s+");

    static String op(AbstractInsnNode n) {
        int code = n.getOpcode();
        return code >= 0 && code < OPS.length ? OPS[code] : "OP_" + code;
    }

    static JsonObject method(MethodNode m) {
        return object("name",m.name,"desc",m.desc,"access",m.access,"signature",m.signature);
    }

    static JsonObject summary(MethodNode m) {
        var data = method(m);
        Map<String,Integer> counts = new TreeMap<>();
        int size = 0, branches = 0, calls = 0;
        for (var n : m.instructions) {
            if (n.getOpcode() < 0) continue;
            counts.merge(op(n),1,Integer::sum);
            size++;
            if (n instanceof JumpInsnNode || n instanceof TableSwitchInsnNode || n instanceof LookupSwitchInsnNode) branches++;
            if (n instanceof MethodInsnNode || n instanceof InvokeDynamicInsnNode) calls++;
        }
        data.add("exceptions",JSON.toJsonTree(m.exceptions));
        data.addProperty("maxStack",m.maxStack);
        data.addProperty("maxLocals",m.maxLocals);
        data.addProperty("instructionCount",size);
        data.addProperty("branchInstructions",branches);
        data.addProperty("callSites",calls);
        data.addProperty("handlers",m.tryCatchBlocks == null ? 0 : m.tryCatchBlocks.size());
        data.add("opcodes",JSON.toJsonTree(counts));
        return data;
    }

    static String clip(String s) {
        if (s.length() <= 2048) return s;
        int end = Character.isHighSurrogate(s.charAt(2047)) ? 2047 : 2048;
        return s.substring(0,end) + "… [truncated]";
    }

    private static JsonObject handle(Handle h) {
        return object("owner",h.getOwner(),"name",h.getName(),"desc",h.getDesc(),
                "tag",h.getTag(),"interface",h.isInterface());
    }

    private static JsonObject constant(Object value) {
        if (value instanceof Handle h) return object("kind","Handle","value",handle(h));
        if (value instanceof Type t) return object("kind","Type","desc",t.getDescriptor());
        if (value instanceof ConstantDynamic d)
            return object("kind","ConstantDynamic","name",d.getName(),"desc",d.getDescriptor(),
                    "bootstrap",handle(d.getBootstrapMethod()),"argumentCount",d.getBootstrapMethodArgumentCount());
        return object("kind",value == null ? "null" : value.getClass().getSimpleName(),
                "value",clip(String.valueOf(value)));
    }

    private static void member(JsonObject row, String owner, String name, String desc) {
        row.addProperty("owner",owner);
        row.addProperty("name",name);
        row.addProperty("desc",desc);
    }

    static JsonObject row(AbstractInsnNode n, int index, int line, Map<LabelNode,Integer> labels) {
        var r = object("index",index,"opcode",op(n));
        if (line >= 0) r.addProperty("line",line);
        if (n instanceof MethodInsnNode x) {
            member(r,x.owner,x.name,x.desc);
            r.addProperty("interface",x.itf);
        } else if (n instanceof FieldInsnNode x) member(r,x.owner,x.name,x.desc);
        else if (n instanceof VarInsnNode x) r.addProperty("slot",x.var);
        else if (n instanceof TypeInsnNode x) r.addProperty("type",x.desc);
        else if (n instanceof IntInsnNode x) r.addProperty("operand",x.operand);
        else if (n instanceof LdcInsnNode x) r.add("constant",constant(x.cst));
        else if (n instanceof IincInsnNode x) {
            r.addProperty("slot",x.var);
            r.addProperty("increment",x.incr);
        } else if (n instanceof JumpInsnNode x) r.addProperty("target",labels.get(x.label));
        else if (n instanceof MultiANewArrayInsnNode x) {
            r.addProperty("desc",x.desc);
            r.addProperty("dimensions",x.dims);
        } else if (n instanceof InvokeDynamicInsnNode x) {
            r.addProperty("name",x.name);
            r.addProperty("desc",x.desc);
            r.add("bootstrap",handle(x.bsm));
            r.addProperty("argumentCount",x.bsmArgs.length);
            var args = new JsonArray();
            for (int i=0; i<Math.min(x.bsmArgs.length,16); i++) args.add(constant(x.bsmArgs[i]));
            r.add("arguments",args);
        } else if (n instanceof TableSwitchInsnNode x) {
            r.addProperty("min",x.min);
            r.addProperty("max",x.max);
            targets(r,x.dflt,x.labels,null,labels);
        } else if (n instanceof LookupSwitchInsnNode x) targets(r,x.dflt,x.labels,x.keys,labels);
        return r;
    }

    private static void targets(JsonObject r, LabelNode fallback, List<LabelNode> cases,
                                List<Integer> keys, Map<LabelNode,Integer> labels) {
        r.addProperty("default",labels.get(fallback));
        r.addProperty("caseCount",cases.size());
        var values = new JsonArray();
        for (int i=0; i<Math.min(128,cases.size()); i++) {
            int key = keys == null ? r.get("min").getAsInt()+i : keys.get(i);
            values.add(object("key",key,"target",labels.get(cases.get(i))));
        }
        r.add("cases",values);
    }
}
