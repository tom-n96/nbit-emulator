import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Select named NCC definitions and their local dependencies for isolated
 * execution tests. External references still require real definitions. */
final class Extract128 {
    static Link128.Unit select(Link128.Unit input,List<String> roots) throws IOException {
        input.validate();
        TreeSet<Integer> boundaries=new TreeSet<>();
        int end=input.code.length;
        for (var table:Link128.TABLES)
            end=Math.min(end,input.labels.getOrDefault(table.marker(),end));
        for (var symbol:input.labels.entrySet())
            if (symbol.getKey().startsWith("NBIT_PART_") && symbol.getValue()<end)
                boundaries.add(symbol.getValue());
        if (boundaries.isEmpty()) throw new IOException("No NCC definition boundaries");
        boundaries.add(end);
        Deque<String> pending=new ArrayDeque<>();
        for (String root:roots) {
            String label=Link128.symbol(root);
            if (!input.exports.contains(label)) throw new IOException("Missing export "+root);
            pending.add(label);
        }
        SortedSet<Integer> live=new TreeSet<>();
        while (!pending.isEmpty()) {
            String label=pending.remove();
            Integer address=input.labels.get(label);
            if (address==null) continue;
            Integer start=boundaries.floor(address);
            if (start==null || start>=end) throw new IOException("Unsupported table dependency "+label);
            if (!live.add(start)) continue;
            int stop=boundaries.higher(start);
            for (var ref:input.refs)
                if (ref.offset()>=start && ref.offset()<stop) pending.add(ref.symbol());
        }
        var result=new Link128.Unit();
        var bytes=new ByteArrayOutputStream();
        for (int start:live) {
            int stop=boundaries.higher(start);
            while ((bytes.size()&31)!=(start&31)) bytes.write(0);
            int delta=bytes.size()-start;
            bytes.write(input.code,start,stop-start);
            for (var entry:input.labels.entrySet()) {
                int pos=entry.getValue();
                if (pos<start || pos>=stop) continue;
                result.labels.put(entry.getKey(),pos+delta);
                if (input.exports.contains(entry.getKey())) result.exports.add(entry.getKey());
            }
            for (var ref:input.refs)
                if (ref.offset()>=start && ref.offset()<stop)
                    result.refs.add(new Link128.Ref(ref.offset()+delta,ref.symbol(),ref.relative(),ref.addend()));
        }
        result.weak.addAll(input.weak);
        result.code=bytes.toByteArray();
        result.validate();
        return result;
    }

    static void run(String[] args) throws IOException {
        if (args.length<4) throw new IOException("extract128 input.o output.o symbol...");
        select(Link128.read(Path.of(args[1])),Arrays.asList(args).subList(3,args.length)).write(Path.of(args[2]));
    }
}
