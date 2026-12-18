import java.math.BigInteger;
import javax.swing.*;
import java.awt.*;
import java.nio.file.*;
import java.util.concurrent.ExecutionException;

final class Editor {
    JFrame window;
    final JTextArea source = area(true), binary = area(false), console = area(false);
    final JComboBox<Engine> engine = new JComboBox<>(Engine.values());
    final JCheckBox lookahead = new JCheckBox("74182 lookahead");
    final JSpinner bits = new JSpinner(new SpinnerNumberModel(64,16,65528,8));
    final JTextField address = new JTextField("0",18);
    final JTextField addressBits = new JTextField("auto",5);
    final JTextField busBits = new JTextField("64",5);
    final JPanel files = new JPanel(new FlowLayout(FlowLayout.LEFT));
    final JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT));
    final JButton pause = new JButton("Pause");
    Cpu cpu;
    String loaded;
    final JComboBox<String> format=new JComboBox<>(new String[]{"Assembly","C (ncc)","Binary"});
    final JTextArea assembly=area(false);
    final JTabbedPane codeTabs=new JTabbedPane();
    int loadedFormat=-1;
    volatile boolean paused;
    volatile long publishedCycles;

    JTextArea area(boolean editable) {
        JTextArea area = new JTextArea();
        area.setEditable(editable);
        area.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 14));
        area.setMargin(new Insets(8,8,8,8));
        return area;
    }

    JScrollPane panel(String title, JTextArea area) {
        JScrollPane pane = new JScrollPane(area);
        pane.setBorder(BorderFactory.createTitledBorder(title));
        pane.setMinimumSize(new Dimension(100,100));
        return pane;
    }

    interface Action { void run() throws Exception; }

    void button(String name, Action action) {
        JButton button = new JButton(name);
        button.addActionListener(e -> {
            try { action.run(); }
            catch (Exception ex) { console.setText(ex.getMessage()); }
        });
        bar.add(button);
    }

    void save(String name, String text) throws Exception {
        JFileChooser picker = new JFileChooser();
        picker.setSelectedFile(new java.io.File(name));
        if (picker.showSaveDialog(window) != JFileChooser.APPROVE_OPTION) return;
        Path path = picker.getSelectedFile().toPath();
        if (Files.exists(path) && JOptionPane.showConfirmDialog(window,"Replace " + path + "?",
                "Save",JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
        Files.writeString(path,text);
    }

    void prepare(boolean reset) throws Exception {
        bits.commitEdit();
        int width = (int)bits.getValue();
        String setting=addressBits.getText().strip();
        int ab=setting.equalsIgnoreCase("auto") ? width : Integer.parseInt(setting);
        int bus=Integer.parseInt(busBits.getText().strip());
        String text = source.getText();
        Engine selected = (Engine)engine.getSelectedItem();
        boolean tree = selected == Engine.OPTIMIZED && lookahead.isSelected();
        if (reset || loadedFormat!=format.getSelectedIndex() || cpu == null || ab!=cpu.agu.bits || bus!=cpu.memory.busBytes*8 || selected != cpu.alu.engine || tree != (cpu.alu.tree != null) || !text.equals(loaded) || width != cpu.width*8 || cpu.halted) {
            boolean c=format.getSelectedIndex()==1;
            String asm=c ? Ncc.compile(text,width) : text;
            byte[] image = Main.load(asm,format.getSelectedIndex()==2,width);
            cpu = new Cpu(width,image,selected,tree,ab,bus);
            loaded = text;
            loadedFormat=format.getSelectedIndex();
            assembly.setText(loadedFormat==2 ? "" : asm);
            assembly.setCaretPosition(0);
            if (codeTabs.getTabCount()>0) codeTabs.setSelectedIndex(c ? 0 : 1);
            binary.setText(Assembler.encode(image));
            binary.setCaretPosition(0);
        }
    }

    BigInteger location() {
        return Main.address(address.getText(),cpu.agu.bits);
    }

    void run() throws Exception {
        prepare(false);
        BigInteger addr = location();
        paused = false;
        busy(true);
        console.setText("Running…");
        long initial = cpu.cycles;
        publishedCycles = initial;
        long started = System.nanoTime();
        Timer progress = new Timer(200, e -> {
            long current = publishedCycles;
            double rate = (current-initial)*1e9/(System.nanoTime()-started);
            console.setText("Running…%n%,d cycles%n%,.0f instructions/s".formatted(current,rate));
        });
        progress.start();
        new SwingWorker<Void,Void>() {
            protected Void doInBackground() {
                while (!paused && !cpu.halted) {
                    cpu.step();
                    if ((cpu.cycles & 255)==0) publishedCycles = cpu.cycles;
                }
                return null;
            }
            protected void done() {
                progress.stop();
                busy(false);
                try { get(); console.setText(cpu.dump(addr)); }
                catch (ExecutionException e) { console.setText(e.getCause().getMessage()); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
        }.execute();
    }

    void busy(boolean running) {
        for (Component c : files.getComponents()) c.setEnabled(!running);
        for (Component c : bar.getComponents()) c.setEnabled(!running);
        lookahead.setEnabled(!running && engine.getSelectedItem() == Engine.OPTIMIZED);
        pause.setEnabled(running);
        source.setEditable(!running);
    }

    void setup() {
        source.setText("""
                ; Multiply 6 by 6
                mov.m #6,r13
                mov.m #6,r14
                mov.m #128,r15
                clr r12
                loop: rra.m r14
                  jnc (skip)
                  add.m r13,r12
                skip: rla r13
                  dec r15
                  jnz (loop)
                mov.m r12,&0
                stop
                """);
        button("Open", () -> {
            JFileChooser picker = new JFileChooser();
            if (picker.showOpenDialog(window) == JFileChooser.APPROVE_OPTION) {
                Path p = picker.getSelectedFile().toPath();
                source.setText(Files.readString(p));
                source.setCaretPosition(0);
                format.setSelectedIndex(p.toString().endsWith(".vbin") ? 2 : p.toString().endsWith(".c") ? 1 : 0);
                assembly.setText("");
                cpu = null;
                binary.setText("");
                console.setText("");
                window.setTitle("nBit Emulator — " + p.getFileName());
            }
        });
        button("Save", () -> save(format.getSelectedIndex()==2 ? "program.vbin" : format.getSelectedIndex()==1 ? "program.c" : "program.vasm",source.getText()));
        button("Export .vbin", () -> { prepare(false); save("program.vbin",binary.getText()); });
        button("Save console", () -> save("console.txt",console.getText()));
        files.add(new JLabel("Engine"));
        files.add(engine);
        files.add(lookahead);
        files.add(new JLabel("Address bits"));
        files.add(addressBits);
        files.add(new JLabel("Bus bits"));
        files.add(busBits);
        engine.addActionListener(e -> lookahead.setEnabled(engine.getSelectedItem() == Engine.OPTIMIZED));
        bar.add(format);
        button("Export ASM", () -> {
            if (format.getSelectedIndex()==2) throw new IllegalArgumentException("Open C or assembly source first");
            prepare(false); save("program.vasm",assembly.getText());
        });
        bar.add(new JLabel("Bits"));
        bar.add(bits);
        button("Compile / Reset", () -> { prepare(true); console.setText(cpu.dump(location())); });
        button("Step", () -> { prepare(false); BigInteger addr = location(); cpu.step(); console.setText(cpu.dump(addr)); });
        button("Run", this::run);
        pause.addActionListener(e -> paused = true);
        bar.add(pause);
        bar.add(new JLabel("Address"));
        bar.add(address);
        button("Read", () -> { if (cpu == null) prepare(false); console.setText(cpu.dump(location())); });
        busy(false);
    }

    void show() {
        window = new JFrame("nBit Emulator");
        setup();
        codeTabs.addTab("Assembly",new JScrollPane(assembly));
        codeTabs.addTab("Machine code",new JScrollPane(binary));
        var right = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,codeTabs,panel("CPU",console));
        right.setResizeWeight(.42);
        var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,panel("Program",source),right);
        split.setResizeWeight(.4);
        JPanel controls = new JPanel(new GridLayout(2,1));
        for (int i=0; i<4; i++) files.add(bar.getComponent(0));
        controls.add(files);
        controls.add(bar);
        JScrollPane toolbar=new JScrollPane(controls, JScrollPane.VERTICAL_SCROLLBAR_NEVER, JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED);
        toolbar.setPreferredSize(new Dimension(200,controls.getPreferredSize().height+22));
        window.add(toolbar,BorderLayout.NORTH);
        window.add(split);
        window.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        window.setSize(1250,680);
        window.setLocationRelativeTo(null);
        window.setVisible(true);
        split.setDividerLocation(.4);
        right.setDividerLocation(.42);
    }
}
