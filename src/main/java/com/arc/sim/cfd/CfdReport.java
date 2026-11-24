package com.arc.sim.cfd;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** PDF report of a CFD study: text plus rendered figures, written with a minimal PDF 1.4 writer (no dependencies). */
final class CfdReport {

    private CfdReport() {
    }

    static void write(File out, CfdPanel p) throws IOException {
        Pdf pdf = new Pdf();
        CfdStudy st = p.study();
        Pdf.Page page = pdf.page();
        page.text(48, 800, 20, true, "ARC-SIM CFD Report");
        page.text(48, 780, 10, false, LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")) + "   " + st.orkFile.getName());
        double y = 752;
        for (String line : p.summaryText().split("\n")) {
            for (String w : wrap(line, 100)) {
                boolean head = w.equals("FAST SOLVER") || w.startsWith("FINITE VOLUME");
                if (head) page.text(48, y, 11, true, w);
                else page.mono(48, y, 8, w);
                y -= head ? 15 : 12;
                if (y < 60) {
                    page = pdf.page();
                    y = 800;
                }
            }
        }
        y -= 10;
        String[] method = {
                "Methods",
                "Fast solver: Hess-Smith axisymmetric source panels with a cylindrical wake extension; Thwaites laminar and",
                "Head turbulent boundary layers (Ludwieg-Tillmann and rough-wall skin friction); Squire-Young body drag; Hoerner",
                "base drag; vortex-lattice fin lift with Barrowman body interference; slender-body nose and transition terms;",
                "Jorgensen crossflow at angle of attack; Prandtl-Glauert compressibility. Valid to about Mach 0.8.",
                "Finite volume: steady incompressible SIMPLE/SIMPLEC with Rhie-Chow fluxes on a body-fitted axisymmetric mesh,",
                "Spalart-Allmaras turbulence resolved to the wall, deferred-correction linearUpwind; fin drag from a planar run",
                "of the fin section at the mean chord. Case files follow OpenFOAM's simpleFoam layout and run there unchanged.",
                "Full 3D: the same body-fitted grid swept around the axis, Cartesian velocity, every fin a layer of solid",
                "cells following its section. Zero angle of attack solves one fin's sector between symmetry planes; an angle",
                "of attack solves the half rocket with pitch-plane symmetry and a freestream far field. Rail buttons and",
                "lugs are not meshed and come from the fast solver.",
                "Checks: laminar flat plate within 4% of Blasius; turbulent flat plate within 6% of Schlichting; ARC V2 body",
                "total drag within 0.2% of OpenFOAM v1912 simpleFoam on the same mesh; CN-alpha and CP within 3% and 2 mm of",
                "OpenRocket's Barrowman model. Base drag behind a blunt base is the least certain term in every method."};
        for (int k = 0; k < method.length; k++) {
            if (y < 60) {
                page = pdf.page();
                y = 800;
            }
            page.text(48, y, k == 0 ? 11 : 9, k == 0, method[k]);
            y -= k == 0 ? 15 : 12;
        }

        PlotPanel[] plots = p.plots(); // cdMach, breakdown, cn, cp, cf, conv, cdHist, sweep
        page = pdf.page();
        page.text(48, 800, 13, true, "Flow field and surface distributions");
        if (p.fvRun() != null || p.fv3Run() != null) {
            page.image(pdf.jpeg(p.fieldView().render(1400, 620)), 48, 520, 500, 221);
            page.text(48, 505, 9, false, p.flowFrom3d()
                    ? "Velocity magnitude over freestream, 3D solution: two meridian planes (top and bottom), with streamlines."
                    : "Velocity magnitude over freestream, finite-volume solution, mirrored about the axis, with streamlines.");
        } else {
            page.text(48, 760, 10, false, "No finite-volume run yet: flow field not available.");
        }
        page.image(pdf.jpeg(plots[3].render(1000, 520)), 48, 250, 500, 240);
        page.image(pdf.jpeg(plots[4].render(1000, 440)), 48, 40, 500, 200);
        page = pdf.page();
        page.text(48, 800, 13, true, "Surface pressure on the rocket");
        page.image(pdf.jpeg(p.surfaceView().render(1400, 700)), 48, 480, 500, 250);
        if (p.fv3Run() != null) {
            page.text(48, 455, 13, true, String.format(Locale.ROOT, "Cross-section at x = %.0f mm (3D run)",
                    p.crossView().stationX() * 1000));
            page.image(pdf.jpeg(p.crossView().render(1000, 760)), 48, 60, 500, 380);
        }

        page = pdf.page();
        page.text(48, 800, 13, true, "Drag and stability");
        page.image(pdf.jpeg(plots[0].render(1000, 520)), 48, 530, 500, 250);
        page.image(pdf.jpeg(plots[1].render(1000, 440)), 48, 300, 500, 215);
        page.image(pdf.jpeg(plots[2].render(1000, 480)), 48, 50, 500, 235);

        if (p.fvRun() != null) {
            page = pdf.page();
            page.text(48, 800, 13, true, "Finite-volume convergence");
            page.image(pdf.jpeg(plots[5].render(1000, 520)), 48, 520, 500, 260);
            page.image(pdf.jpeg(plots[6].render(1000, 520)), 48, 240, 500, 260);
        }
        List<CfdStudy.FinDesign> rows = p.sweepRows();
        if (!rows.isEmpty()) {
            page = pdf.page();
            page.text(48, 800, 13, true, "Fin sweep (" + rows.size() + " designs)");
            page.image(pdf.jpeg(plots[7].render(1000, 520)), 48, 520, 500, 260);
            y = 495;
            page.mono(48, y, 8, String.format(Locale.ROOT, "%-5s %-5s %-8s %-8s %-8s %-8s %-7s %-8s %-8s %-8s %-8s",
                    "Rank", "Fins", "Root", "Tip", "Span", "Sweep", "Cd", "Launch", "Burnout", "Mass g", "Apogee"));
            y -= 13;
            for (int k = 0; k < Math.min(30, rows.size()); k++) {
                CfdStudy.FinDesign d = rows.get(k);
                page.mono(48, y, 8, String.format(Locale.ROOT, "%-5d %-5d %-8.1f %-8.1f %-8.1f %-8.1f %-7.4f %-8.2f %-8.2f %-8.1f %-8.1f",
                        d.rank, d.fins.count, d.fins.rootChord * 1000, d.fins.tipChord * 1000, d.fins.span * 1000,
                        d.fins.sweep * 1000, d.cd, d.marginLaunch, d.marginBurnout, d.finMass * 1000, d.apogee));
                y -= 12;
            }
            page.text(48, y - 6, 8, false, "Lengths in mm; margins in calibers; apogee from a vertical 1-DOF flight with the CFD drag curve.");
        }
        pdf.write(out);
    }

    static List<String> wrap(String s, int width) {
        List<String> out = new ArrayList<>();
        String indent = s.replaceAll("^(\\s*).*$", "$1");
        while (s.length() > width) {
            int cut = s.lastIndexOf(' ', width);
            if (cut <= indent.length()) cut = width;
            out.add(s.substring(0, cut));
            s = indent + "    " + s.substring(cut).trim();
        }
        out.add(s);
        return out;
    }

    /** Minimal PDF writer: Helvetica text (WinAnsi) and JPEG images. */
    static final class Pdf {
        final List<byte[]> images = new ArrayList<>();
        final List<int[]> imageSizes = new ArrayList<>();
        final List<Page> pages = new ArrayList<>();

        final class Page {
            final StringBuilder content = new StringBuilder();
            final List<Integer> used = new ArrayList<>();

            void text(double x, double y, double size, boolean bold, String s) {
                content.append(String.format(Locale.ROOT, "BT /%s %.1f Tf %.2f %.2f Td (%s) Tj ET%n", bold ? "F2" : "F1",
                        size, x, y, esc(s)));
            }

            void mono(double x, double y, double size, String s) {
                content.append(String.format(Locale.ROOT, "BT /F3 %.1f Tf %.2f %.2f Td (%s) Tj ET%n", size, x, y, esc(s)));
            }

            void image(int id, double x, double y, double w, double h) {
                used.add(id);
                content.append(String.format(Locale.ROOT, "q %.2f 0 0 %.2f %.2f %.2f cm /Im%d Do Q%n", w, h, x, y, id));
            }
        }

        Page page() {
            Page p = new Page();
            pages.add(p);
            return p;
        }

        int jpeg(BufferedImage img) throws IOException {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            ImageWriter w = ImageIO.getImageWritersByFormatName("jpeg").next();
            ImageWriteParam prm = w.getDefaultWriteParam();
            prm.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            prm.setCompressionQuality(0.9f);
            try (MemoryCacheImageOutputStream ios = new MemoryCacheImageOutputStream(bos)) {
                w.setOutput(ios);
                w.write(null, new IIOImage(img, null, null), prm);
            }
            w.dispose();
            images.add(bos.toByteArray());
            imageSizes.add(new int[]{img.getWidth(), img.getHeight()});
            return images.size() - 1;
        }

        static String esc(String s) {
            String t = s.replace("νₜ", "nu_t").replace("ν", "nu").replace("α", "alpha").replace("ρ", "rho")
                    .replace("³", "3").replace("²", "2").replace("∞", "inf");
            StringBuilder sb = new StringBuilder();
            for (char c : t.toCharArray()) {
                if (c == '(' || c == ')' || c == '\\') sb.append('\\').append(c);
                else if (c < 32) continue;
                else if (c > 255) sb.append('?');
                else sb.append(c);
            }
            return sb.toString();
        }

        void write(File f) throws IOException {
            List<Integer> offsets = new ArrayList<>();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write("%PDF-1.4\n%âãÏÓ\n".getBytes(StandardCharsets.ISO_8859_1));
            int nImg = images.size(), nPages = pages.size();
            // Object numbers: 1 catalog, 2 pages, 3-5 fonts F1 F2 F3, 6.. images, then page + content pairs.
            int firstImg = 6, firstPage = firstImg + nImg;
            obj(out, offsets, 1, "<< /Type /Catalog /Pages 2 0 R >>");
            StringBuilder kids = new StringBuilder();
            for (int k = 0; k < nPages; k++) kids.append(firstPage + 2 * k).append(" 0 R ");
            obj(out, offsets, 2, "<< /Type /Pages /Kids [" + kids + "] /Count " + nPages + " >>");
            obj(out, offsets, 3, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>");
            obj(out, offsets, 4, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold /Encoding /WinAnsiEncoding >>");
            obj(out, offsets, 5, "<< /Type /Font /Subtype /Type1 /BaseFont /Courier /Encoding /WinAnsiEncoding >>");
            for (int k = 0; k < nImg; k++) {
                int[] sz = imageSizes.get(k);
                byte[] data = images.get(k);
                offsets.add(out.size());
                out.write(String.format(Locale.ROOT, "%d 0 obj\n<< /Type /XObject /Subtype /Image /Width %d /Height %d /ColorSpace /DeviceRGB "
                        + "/BitsPerComponent 8 /Filter /DCTDecode /Length %d >>\nstream\n", firstImg + k, sz[0], sz[1], data.length)
                        .getBytes(StandardCharsets.ISO_8859_1));
                out.write(data);
                out.write("\nendstream\nendobj\n".getBytes(StandardCharsets.ISO_8859_1));
            }
            for (int k = 0; k < nPages; k++) {
                Page p = pages.get(k);
                StringBuilder xo = new StringBuilder();
                for (int id : p.used) xo.append("/Im").append(id).append(' ').append(firstImg + id).append(" 0 R ");
                obj(out, offsets, firstPage + 2 * k, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 3 0 R /F2 4 0 R /F3 5 0 R >> "
                        + "/XObject << " + xo + ">> >> /Contents " + (firstPage + 2 * k + 1) + " 0 R >>");
                byte[] c = p.content.toString().getBytes(StandardCharsets.ISO_8859_1);
                offsets.add(out.size());
                out.write(((firstPage + 2 * k + 1) + " 0 obj\n<< /Length " + c.length + " >>\nstream\n").getBytes(StandardCharsets.ISO_8859_1));
                out.write(c);
                out.write("\nendstream\nendobj\n".getBytes(StandardCharsets.ISO_8859_1));
            }
            int xref = out.size();
            int n = offsets.size() + 1;
            StringBuilder x = new StringBuilder("xref\n0 " + n + "\n0000000000 65535 f \n");
            for (int off : offsets) x.append(String.format(Locale.ROOT, "%010d 00000 n \n", off));
            x.append("trailer\n<< /Size ").append(n).append(" /Root 1 0 R >>\nstartxref\n").append(xref).append("\n%%EOF\n");
            out.write(x.toString().getBytes(StandardCharsets.ISO_8859_1));
            try (OutputStream os = new FileOutputStream(f)) {
                out.writeTo(os);
            }
        }

        private static void obj(ByteArrayOutputStream out, List<Integer> offsets, int num, String body) throws IOException {
            offsets.add(out.size());
            out.write((num + " 0 obj\n" + body + "\nendobj\n").getBytes(StandardCharsets.ISO_8859_1));
        }
    }
}
