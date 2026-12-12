package forge.gamemodes.quest.bazaar;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

import forge.gamemodes.quest.data.QuestAssets;
import forge.util.xml.XmlSerializer;

/**
 * TODO: Write javadoc for this type.
 * 
 */
public class QuestPetStorage {

    private Map<Integer, List<QuestPetController>> petsBySlot = new HashMap<>();

    private Map<String, QuestPetController> petsByName = new HashMap<>();

    /**
     * TODO: Write javadoc for Constructor.
     * 
     * @param file File
     */
    public QuestPetStorage(final File file) {
        DocumentBuilder builder;
        try {
            builder = DocumentBuilderFactory.newInstance().newDocumentBuilder();
            final Document document = builder.parse(file);

            final XmlSerializer xs = new XmlSerializer();
            // allow any type from the same package
            xs.allowTypesByWildcard(QuestPetStorage.class.getPackage().getName() + ".*");
            xs.processAnnotations(QuestPetStats.class);

            final NodeList xmlPets = document.getElementsByTagName("pets").item(0).getChildNodes();
            for (int iN = 0; iN < xmlPets.getLength(); iN++) {
                final Node n = xmlPets.item(iN);
                if (n.getNodeType() != Node.ELEMENT_NODE) {
                    continue;
                }

                final QuestPetController petCtrl = xs.fromXmlAs((Element) n, QuestPetController.class);
                this.addToMap(petCtrl);
            }

        } catch (final SAXException | IOException | ParserConfigurationException e) {
            e.printStackTrace();
        }
    }

    /**
     * TODO: Write javadoc for this method.
     * 
     * @param petCtrl
     */
    private void addToMap(final QuestPetController petCtrl) {
        final int iSlot = petCtrl.getSlot();
        /*
        * Refactoring this to List<QuestPetController> list = this.petsBySlot.computeIfAbsent(Integer.valueOf(iSlot), k -> new ArrayList<QuestPetController>());
        * will cause Android not to compile
        * */
        List<QuestPetController> list = this.petsBySlot.computeIfAbsent(iSlot, k -> new ArrayList<>());
        this.petsByName.put(petCtrl.getName(), petCtrl);
        list.add(petCtrl);
    }

    /**
     * TODO: Write javadoc for this method.
     * 
     * @param petName String
     * @return QuestPetController
     */
    public QuestPetController getPet(final String petName) {
        return this.petsByName.get(petName);
    }

    /**
     * TODO: Write javadoc for this method.
     * 
     * @param iSlot int
     * @param qA QuestAssets
     * @return List
     */
    public List<QuestPetController> getAvaliablePets(final int iSlot, final QuestAssets qA) {
        final List<QuestPetController> result = new ArrayList<>();
        final List<QuestPetController> allPossible = this.petsBySlot.get(iSlot);
        if (null != allPossible) {
            for (final QuestPetController c : allPossible) {
                if (qA.getPetLevel(c.getSaveFileKey()) > 0) {
                    result.add(c);
                }
            }
        }
        return result;
    }

    /**
     * 
     * TODO: Write javadoc for this method.
     * @param iSlot int
     * @return List<QuestPetController>
     */
    public List<QuestPetController> getAllPets(final int iSlot) {
        final List<QuestPetController> result = new ArrayList<>();
        final List<QuestPetController> allPossible = this.petsBySlot.get(iSlot);
        if (null != allPossible) {
            result.addAll(allPossible);
        }
        return result;
    }

}
