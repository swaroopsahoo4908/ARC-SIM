/*
 * The main program of ArcSim.app: runs Java inside this process.
 *
 * It used to be a shell script ending in "exec java". macOS 26 doesn't show the menu bar icon of a program that an
 * app's main program handed over to, so the app has to be the program that has the icon. Java's own "java" command is
 * a small shell around the library libjli; this is another one. What to run comes from Contents/Resources/start.sh.
 *
 * On a Mac, JLI_Launch keeps the first thread for the windows and calls main() again on a new one, with the same
 * arguments; the second call goes straight to JLI_Launch, which then starts Java and doesn't return.
 *
 * Build: python tools/launcher/build.py (needs the ziglang package, works on any system).
 */
#include <dlfcn.h>
#include <fcntl.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/wait.h>
#include <unistd.h>
#ifdef __APPLE__
#include <mach-o/dyld.h>
#define JLI "libjli.dylib"
#else
#define JLI "libjli.so" /* to try it out elsewhere */
#endif

typedef int (*launch_t)(int argc, char **argv, int jargc, const char **jargv, int appclassc, const char **appclassv, const char *fullversion,
                        const char *dotversion, const char *pname, const char *lname, unsigned char javaargs, unsigned char cpwildcard,
                        unsigned char javaw, int ergo);

static launch_t launch;

static int run(int argc, char **argv) {
    return launch(argc, argv, 0, NULL, 0, NULL, "", "0.0", "java", "java", 0, 1, 0, 0);
}

/* What start.sh prints, or NULL when it found a problem; it has told the user then. */
static char *plan(const char *script) {
    int p[2];
    if (pipe(p) != 0) return NULL;
    pid_t child = fork();
    if (child < 0) return NULL;
    if (child == 0) {
        dup2(p[1], 1);
        close(p[0]);
        close(p[1]);
        execl("/bin/bash", "bash", script, "--plan", (char *) NULL);
        _exit(127);
    }
    close(p[1]);
    size_t size = 65536, n = 0;
    char *text = malloc(size);
    ssize_t got;
    while (n < size - 1 && (got = read(p[0], text + n, size - 1 - n)) > 0) n += (size_t) got;
    text[n] = 0;
    close(p[0]);
    int status = 1;
    waitpid(child, &status, 0);
    return WIFEXITED(status) && WEXITSTATUS(status) == 0 ? text : NULL;
}

__attribute__((visibility("default"))) int main(int argc, char **argv) {
    if (launch != NULL) return run(argc, argv);

    char self[PATH_MAX], real[PATH_MAX], script[PATH_MAX + 64];
#ifdef __APPLE__
    uint32_t size = sizeof self;
    if (_NSGetExecutablePath(self, &size) != 0) return 1;
#else
    ssize_t size = readlink("/proc/self/exe", self, sizeof self - 1);
    if (size < 0) return 1;
    self[size] = 0;
#endif
    if (realpath(self, real) == NULL) return 1;
    *strrchr(real, '/') = 0;
    snprintf(script, sizeof script, "%s/../Resources/start.sh", real);

    char *text = plan(script);
    if (text == NULL) return 1;
    int log = open("/tmp/arcsim_app_log.txt", O_WRONLY | O_CREAT | O_TRUNC, 0644);
    if (log >= 0) {
        dup2(log, 1);
        dup2(log, 2);
        close(log);
    }

    char *home = strsep(&text, "\n");
    char **a = calloc((size_t) argc + 64, sizeof *a);
    int n = 0;
    a[n++] = "java";
    for (char *line; n < 60 && (line = strsep(&text, "\n")) != NULL;) if (*line) a[n++] = line;
    for (int i = 1; i < argc; i++) if (strncmp(argv[i], "-psn_", 5) != 0) a[n++] = argv[i];

    char lib[PATH_MAX];
    snprintf(lib, sizeof lib, "%s/lib/" JLI, home);
    void *jli = home && *home ? dlopen(lib, RTLD_NOW | RTLD_GLOBAL) : NULL;
    launch = jli ? (launch_t) dlsym(jli, "JLI_Launch") : NULL;
    if (launch != NULL) return run(n, a);

    fprintf(stderr, "Couldn't run Java inside ArcSim.app (%s), so the menu bar icon may be missing.\n", jli ? "no JLI_Launch" : dlerror());
    char **b = calloc((size_t) argc + 2, sizeof *b);
    b[0] = "bash";
    b[1] = script;
    for (int i = 1; i < argc; i++) b[i + 1] = argv[i];
    execv("/bin/bash", b);
    return 1;
}
