/*
 * Copyright 2020-2023 Equinix, Inc
 * Copyright 2014-2023 The Billing Project, LLC
 *
 * The Billing Project licenses this file to you under the Apache License, version 2.0
 * (the "License"); you may not use this file except in compliance with the
 * License.  You may obtain a copy of the License at:
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.  See the
 * License for the specific language governing permissions and limitations
 * under the License.
 */

package org.killbill.billing.osgi.bundles.kpm.impl;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.Set;

import org.killbill.billing.osgi.api.PluginStateChange;
import org.killbill.billing.osgi.api.PluginsInfoApi;
import org.killbill.billing.osgi.bundles.kpm.KPMPluginException;
import org.killbill.billing.osgi.bundles.kpm.KpmProperties;
import org.killbill.billing.osgi.bundles.kpm.PluginIdentifiersDAO;
import org.killbill.billing.osgi.bundles.kpm.PluginIdentifiersDAO.PluginIdentifiersModel;
import org.killbill.billing.osgi.bundles.kpm.PluginManager.GetAvailablePluginsModel;
import org.killbill.billing.osgi.bundles.kpm.TestUtils;
import org.killbill.billing.osgi.libs.killbill.OSGIKillbillAPI;
import org.killbill.billing.security.api.SecurityApi;
import org.killbill.billing.util.nodes.KillbillNodesApi;
import org.killbill.billing.util.nodes.NodeInfo;
import org.mockito.Mockito;
import org.testng.Assert;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

// Slow test because DefaultPluginManager operations will call remote HTTP call
public class TestDefaultPluginManager {

    private DefaultPluginManager pluginManager;

    @BeforeMethod(groups = "slow")
    public void beforeMethod() {
        final NodeInfo nodeInfo = Mockito.mock(NodeInfo.class);
        Mockito.when(nodeInfo.getKillbillVersion()).thenReturn("0.18.0");

        final KillbillNodesApi nodesApi = Mockito.mock(KillbillNodesApi.class);
        Mockito.when(nodesApi.getCurrentNodeInfo()).thenReturn(nodeInfo);

        final OSGIKillbillAPI osgiKillbillAPI = Mockito.mock(OSGIKillbillAPI.class);
        Mockito.when(osgiKillbillAPI.getKillbillNodesApi()).thenReturn(nodesApi);

        final Properties properties = TestUtils.getTestProperties();
        properties.setProperty("org.killbill.billing.plugin.kpm.availablePlugins.cache.enabled", "true");
        final KpmProperties kpmProperties = new KpmProperties(properties);

        final PluginIdentifiersDAO pluginIdentifiersDAO = new FileBasedPluginIdentifiersDAO(kpmProperties);

        final DefaultPluginManager toSpy = new DefaultPluginManager(osgiKillbillAPI, kpmProperties);
        pluginManager = Mockito.spy(toSpy);
        Mockito.doReturn(pluginIdentifiersDAO).when(pluginManager).createPluginIdentifiersDAO(kpmProperties);
    }

    @Test(groups = "slow")
    public void testGetAvailablePlugins() {
        // Get plugin info from actual, default, killbill plugins_directory.yml. See DefaultPluginsDirectoryDAO
        GetAvailablePluginsModel result = pluginManager.getAvailablePlugins("0.24.0", true);
        Assert.assertEquals(result.getKillbillArtifactsVersion().getKillbill(), "0.24.0");
        Assert.assertFalse(result.getAvailablePlugins().isEmpty());

        try {
            result = pluginManager.getAvailablePlugins("not-exist", true);
            Assert.fail();
        } catch (final KPMPluginException e) {
            Assert.assertTrue(e.getMessage().contains("Unable to get killbill version info"));
        }

        // will never throw an exception
        result = pluginManager.getAvailablePlugins("not-exist", false);
        // will return VersionsProvider.ZERO
        Assert.assertEquals(result.getKillbillArtifactsVersion().getKillbill(), "0.0.0");
        // will return PluginsDirectoryDAO.NONE
        Assert.assertTrue(result.getAvailablePlugins().isEmpty());
    }

    @Test(groups = "fast")
    public void testUninstallWithoutVersion() throws IOException {
        final Path tempBundleDir = Files.createTempDirectory("test-kpm-plugin-manager");
        try {
            final SecurityApi securityApi = Mockito.mock(SecurityApi.class);
            final PluginsInfoApi pluginsInfoApi = Mockito.mock(PluginsInfoApi.class);
            final OSGIKillbillAPI osgiKillbillAPI = Mockito.mock(OSGIKillbillAPI.class);
            Mockito.when(osgiKillbillAPI.getSecurityApi()).thenReturn(securityApi);
            Mockito.when(osgiKillbillAPI.getPluginsInfoApi()).thenReturn(pluginsInfoApi);

            final KpmProperties kpmProperties = TestUtils.getKpmProperties(tempBundleDir.toString());
            final DefaultPluginManager manager = new DefaultPluginManager(osgiKillbillAPI, kpmProperties);
            final DefaultPluginFileService fileService = new DefaultPluginFileService(kpmProperties);
            final DefaultPluginInstaller installer = new DefaultPluginInstaller(fileService);
            final FileBasedPluginIdentifiersDAO identifiersDAO = new FileBasedPluginIdentifiersDAO(kpmProperties);

            final Path downloadedFile = TestUtils.getTestPath("plugins", "uri-installer-test", "temp", "downloaded-file-jar.txt");
            installer.install(downloadedFile, "superjar", "1.0.0");
            identifiersDAO.add("superjar", "1.0.0");
            installer.install(downloadedFile, "superjar", "1.0.1");
            identifiersDAO.add("superjar", "1.0.1");

            // First uninstall without version removes latest (1.0.1) and updates plugin_identifiers.json to 1.0.0
            manager.uninstall("superjar", null);
            Assert.assertFalse(Files.exists(fileService.getPluginDirByPluginKeyAndVersion("superjar", "1.0.1")));
            Assert.assertTrue(Files.exists(fileService.getPluginDirByPluginKeyAndVersion("superjar", "1.0.0")));
            final Set<PluginIdentifiersModel> identifiersAfterFirst = identifiersDAO.getPluginIdentifiers();
            Assert.assertEquals(identifiersAfterFirst.size(), 1);
            Assert.assertEquals(identifiersAfterFirst.iterator().next().getPluginIdentifier().getVersion(), "1.0.0");
            Mockito.verify(pluginsInfoApi).notifyOfStateChanged(PluginStateChange.DISABLED, "superjar", "superjar-plugin", "1.0.1", null);

            // Second uninstall without version removes last version (1.0.0) and removes entry from plugin_identifiers.json
            manager.uninstall("superjar", null);
            Assert.assertFalse(Files.exists(fileService.getPluginDirByPluginKey("superjar")));
            Assert.assertTrue(identifiersDAO.getPluginIdentifiers().isEmpty());
            Mockito.verify(pluginsInfoApi).notifyOfStateChanged(PluginStateChange.DISABLED, "superjar", "superjar-plugin", "1.0.0", null);

            // Third uninstall when no version exists throws KPMPluginException without notifying
            try {
                manager.uninstall("superjar", null);
                Assert.fail("Expected KPMPluginException when uninstalling non-installed plugin without version");
            } catch (final KPMPluginException expected) {
                Assert.assertTrue(expected.getMessage().contains("superjar"));
            }
            Mockito.verifyNoMoreInteractions(pluginsInfoApi);
        } finally {
            FilesUtils.deleteRecursively(tempBundleDir);
        }
    }

}
