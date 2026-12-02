package ba.sake.deder.client.cli;

import java.util.Map;
import java.util.function.Consumer;
import java.io.*;
import java.util.concurrent.TimeUnit;

class SubprocessRunner implements Runnable {

	private final String[] command;
	private final Map<String, String> envVars;
	private final Consumer<String> log;
	private volatile Process runningSubprocess = null;
    private int exitCode = -1; // -1 means unknown

	public SubprocessRunner(String[] command, Map<String, String> envVars, Consumer<String> log) {
		this.command = command;
		this.envVars = envVars;
		this.log = log;
	}

	@Override
	public void run() {
		// Kill the subprocess if the client JVM goes away (SIGTERM, SIGHUP, System.exit),
		// otherwise it would be orphaned and keep running.
		var shutdownHook = new Thread(() -> killSubprocess(2), "SubprocessRunnerShutdownHook");
		var hookRegistered = false;
		try {
			var processBuilder = new ProcessBuilder(command);
			processBuilder.environment().putAll(envVars);
			processBuilder.inheritIO();
			Runtime.getRuntime().addShutdownHook(shutdownHook);
			hookRegistered = true;
			runningSubprocess = processBuilder.start();
			runningSubprocess.waitFor();
			exitCode = runningSubprocess.exitValue();
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		} catch (InterruptedException e1) {
			if (runningSubprocess != null) {
				log.accept("Killing previous subprocess...");
				killSubprocess(5);
			}
		} catch (IllegalStateException e) {
			// JVM is already shutting down, cannot register the hook; don't start the subprocess
			hookRegistered = false;
		} finally {
			if (hookRegistered) {
				try {
					Runtime.getRuntime().removeShutdownHook(shutdownHook);
				} catch (IllegalStateException e) {
					// JVM is shutting down, the hook is running/will run
				}
			}
		}
	}

	private void killSubprocess(int gracefulWaitSeconds) {
		var process = runningSubprocess;
		if (process == null || !process.isAlive()) {
			return;
		}
		var descendants = process.descendants().toList();
		process.destroy();
		descendants.forEach(ProcessHandle::destroy);
		try {
			process.waitFor(gracefulWaitSeconds, TimeUnit.SECONDS);
		} catch (InterruptedException e) {
			// ignore
		} finally {
			if (process.isAlive()) {
				log.accept("Forcibly killing previous subprocess...");
				process.destroyForcibly();
			}
			descendants.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
		}
	}

    public int getExitCode() {
        return exitCode;
    }
}
